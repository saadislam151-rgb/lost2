package com.example.findmyphone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.telephony.SmsManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * While "ringing", this runs three things together so the phone is easy to
 * find whether you can hear it, feel it, or see it:
 *   - A loud looping alert sound on the ALARM stream (bypasses silent mode
 *     on most devices, same mechanism the built-in alarm clock uses).
 *   - Continuous vibration.
 *   - The camera flashlight blinking on/off.
 *
 * None of these three need a dangerous runtime permission (VIBRATE is a
 * normal manifest permission; CameraManager.setTorchMode doesn't require
 * CAMERA permission), so this doesn't add any new permission prompts.
 *
 * Start with ACTION_START, stop with ACTION_STOP — one command controls all
 * three at once. Reports back by SMS on success/failure instead of failing
 * silently.
 */
class RingService : Service() {

    private var mediaPlayer: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var originalAlarmVolume: Int? = null

    private var vibrator: Vibrator? = null

    private var cameraManager: CameraManager? = null
    private var flashCameraId: String? = null
    private var torchOn = false
    private val blinkHandler = Handler(Looper.getMainLooper())
    private var blinkRunnable: Runnable? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val sender = intent?.getStringExtra(EXTRA_SENDER)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.e("RingService", "Notification permission not granted, cannot ring")
            sender?.let {
                sendSms(it, "Find My Phone: RING failed — notification permission is not granted. Open the app > tap 'Fix notification permission'.")
            }
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            when (intent?.action) {
                ACTION_STOP -> {
                    startForeground(NOTIFICATION_ID, buildNotification("Stopping..."))
                    stopEverything()
                    sender?.let { sendSms(it, "Find My Phone: sound, vibration, and flashlight stopped.") }
                    stopSelf()
                    return START_NOT_STICKY
                }
                else -> {
                    startForeground(NOTIFICATION_ID, buildNotification("Ringing..."))
                    val soundOk = startRinging()
                    startVibrating()
                    val flashOk = startFlashBlinking()

                    val parts = mutableListOf<String>()
                    if (soundOk) parts.add("sound") else parts.add("sound FAILED")
                    parts.add("vibration")
                    if (flashOk) parts.add("flashlight") else parts.add("flashlight unavailable")

                    sender?.let {
                        sendSms(it, "Find My Phone: active (${parts.joinToString(", ")}). Text your keyword + \"RING STOP\" to silence.")
                    }
                    return START_STICKY
                }
            }
        } catch (e: SecurityException) {
            Log.e("RingService", "startForeground blocked", e)
            sender?.let { sendSms(it, "Find My Phone: RING failed — permission blocked (${e.message}).") }
            stopSelf()
            return START_NOT_STICKY
        }
    }

    // ---------- Sound ----------

    private fun startRinging(): Boolean {
        if (mediaPlayer != null) return true

        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val am = audioManager ?: return false

        originalAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
        val maxVolume = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        am.setStreamVolume(AudioManager.STREAM_ALARM, maxVolume, 0)

        val alertUri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getValidRingtoneUri(this)

        if (alertUri == null) {
            Log.e("RingService", "No alarm/ringtone URI available on this device")
            return false
        }

        return try {
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@RingService, alertUri)
                isLooping = true
                prepare()
                start()
            }
            true
        } catch (e: Exception) {
            Log.e("RingService", "Failed to start ringing", e)
            false
        }
    }

    private fun stopRinging() {
        mediaPlayer?.let {
            try {
                if (it.isPlaying) it.stop()
                it.release()
            } catch (_: Exception) {}
        }
        mediaPlayer = null

        originalAlarmVolume?.let { vol ->
            audioManager?.setStreamVolume(AudioManager.STREAM_ALARM, vol, 0)
        }
        originalAlarmVolume = null
    }

    // ---------- Vibration ----------

    private fun startVibrating() {
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        val v = vibrator ?: return
        if (!v.hasVibrator()) return

        // Buzz 500ms, pause 500ms, repeat indefinitely (repeat index 0)
        val pattern = longArrayOf(0, 500, 500)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(pattern, 0)
            }
        } catch (e: Exception) {
            Log.e("RingService", "Failed to start vibration", e)
        }
    }

    private fun stopVibrating() {
        try {
            vibrator?.cancel()
        } catch (_: Exception) {}
        vibrator = null
    }

    // ---------- Flashlight ----------

    private fun startFlashBlinking(): Boolean {
        cameraManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val cm = cameraManager ?: return false

        flashCameraId = try {
            cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (e: Exception) {
            Log.e("RingService", "Failed to enumerate cameras for flash", e)
            null
        }

        val id = flashCameraId ?: return false // no flash on this device

        blinkRunnable = object : Runnable {
            override fun run() {
                try {
                    torchOn = !torchOn
                    cm.setTorchMode(id, torchOn)
                } catch (e: Exception) {
                    Log.e("RingService", "Torch toggle failed", e)
                }
                blinkHandler.postDelayed(this, BLINK_INTERVAL_MS)
            }
        }
        blinkHandler.postDelayed(blinkRunnable as Runnable, BLINK_INTERVAL_MS)
        return true
    }

    private fun stopFlashBlinking() {
        blinkRunnable?.let { blinkHandler.removeCallbacks(it) }
        blinkRunnable = null
        try {
            flashCameraId?.let { cameraManager?.setTorchMode(it, false) }
        } catch (_: Exception) {}
        flashCameraId = null
        torchOn = false
    }

    // ---------- Shared ----------

    private fun stopEverything() {
        stopRinging()
        stopVibrating()
        stopFlashBlinking()
    }

    private fun sendSms(to: String, text: String) {
        try {
            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(text)
            smsManager.sendMultipartTextMessage(to, null, parts, null, null)
        } catch (e: Exception) {
            Log.e("RingService", "Failed to send confirmation SMS", e)
        }
    }

    private fun buildNotification(status: String): Notification {
        val channelId = "find_my_phone_ring_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Find My Phone - Ring", NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Find My Phone")
            .setContentText("$status text your keyword + \"RING STOP\" to silence")
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopEverything()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.example.findmyphone.action.RING_START"
        const val ACTION_STOP = "com.example.findmyphone.action.RING_STOP"
        const val EXTRA_SENDER = "extra_sender"
        private const val NOTIFICATION_ID = 43
        private const val BLINK_INTERVAL_MS = 400L
    }
}
