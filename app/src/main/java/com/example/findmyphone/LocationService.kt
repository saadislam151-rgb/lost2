package com.example.findmyphone

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.telephony.SmsManager
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.LocationServices

/**
 * Gets a location fix and texts it back to the sender.
 *
 * Priority order, chosen so this works with mobile data OFF:
 *  1. Raw GPS_PROVIDER via LocationManager (satellite-only, no data/Wi-Fi needed).
 *     Given up to GPS_TIMEOUT_MS to get a fix, since a cold GPS lock without
 *     A-GPS assistance data (which itself needs a data connection) can take
 *     longer than the few seconds you'd see with data on.
 *  2. Last known GPS fix, if step 1 times out with nothing.
 *  3. Last known NETWORK_PROVIDER fix (needs Wi-Fi or cell data — only useful
 *     if data/Wi-Fi happens to be on).
 *  4. Google Play Services FusedLocationProviderClient, as a final fallback.
 */
class LocationService : Service() {

    private lateinit var locationManager: LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private var gpsListener: LocationListener? = null
    private var timeoutRunnable: Runnable? = null
    private var replied = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val sender = intent?.getStringExtra(EXTRA_SENDER)
        startForeground(NOTIFICATION_ID, buildNotification())

        if (sender.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            sendSmsOnce(sender, "Find My Phone: location permission not granted on this device.")
            stopSelf()
            return START_NOT_STICKY
        }

        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        startGpsFix(sender)
        return START_NOT_STICKY
    }

    private fun startGpsFix(sender: String) {
        if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            Log.w("LocationService", "GPS provider disabled, skipping straight to fallback")
            runFallbackChain(sender)
            return
        }

        gpsListener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                finishWithLocation(sender, location, "GPS")
            }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {
                if (!replied) runFallbackChain(sender)
            }
        }

        try {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                0L,
                0f,
                gpsListener as LocationListener,
                Looper.getMainLooper()
            )
        } catch (e: SecurityException) {
            Log.e("LocationService", "GPS request failed", e)
            runFallbackChain(sender)
            return
        }

        timeoutRunnable = Runnable {
            if (!replied) {
                Log.w("LocationService", "GPS fix timed out after ${GPS_TIMEOUT_MS}ms, falling back")
                runFallbackChain(sender)
            }
        }
        handler.postDelayed(timeoutRunnable as Runnable, GPS_TIMEOUT_MS)
    }

    private fun runFallbackChain(sender: String) {
        stopGpsListening()

        val lastGps = safeLastKnown(LocationManager.GPS_PROVIDER)
        if (lastGps != null && isFresh(lastGps)) {
            finishWithLocation(sender, lastGps, "GPS (last known)")
            return
        }

        val lastNetwork = safeLastKnown(LocationManager.NETWORK_PROVIDER)
        if (lastNetwork != null && isFresh(lastNetwork)) {
            finishWithLocation(sender, lastNetwork, "network (last known)")
            return
        }

        tryFusedFallback(sender, lastGps ?: lastNetwork)
    }

    private fun tryFusedFallback(sender: String, staleFallback: Location?) {
        try {
            val client = LocationServices.getFusedLocationProviderClient(this)
            client.lastLocation
                .addOnSuccessListener { loc: Location? ->
                    val best = loc ?: staleFallback
                    if (best != null) {
                        finishWithLocation(sender, best, if (loc != null) "fused" else "stale fallback")
                    } else {
                        sendSmsOnce(sender, "Find My Phone: could not get a location fix (no GPS signal, no data).")
                        stopSelf()
                    }
                }
                .addOnFailureListener {
                    if (staleFallback != null) {
                        finishWithLocation(sender, staleFallback, "stale fallback")
                    } else {
                        sendSmsOnce(sender, "Find My Phone: could not get a location fix.")
                        stopSelf()
                    }
                }
        } catch (e: Exception) {
            if (staleFallback != null) {
                finishWithLocation(sender, staleFallback, "stale fallback")
            } else {
                sendSmsOnce(sender, "Find My Phone: could not get a location fix.")
                stopSelf()
            }
        }
    }

    private fun safeLastKnown(provider: String): Location? {
        return try {
            if (locationManager.isProviderEnabled(provider)) {
                locationManager.getLastKnownLocation(provider)
            } else null
        } catch (e: SecurityException) {
            null
        }
    }

    private fun isFresh(location: Location, maxAgeMs: Long = 15 * 60 * 1000L): Boolean {
        val age = System.currentTimeMillis() - location.time
        return age in 0..maxAgeMs
    }

    private fun finishWithLocation(sender: String, location: Location, source: String) {
        stopGpsListening()
        val link = "https://maps.google.com/?q=${location.latitude},${location.longitude}"
        sendSmsOnce(sender, "Device location [$source, ~${location.accuracy.toInt()}m]: $link")
        stopSelf()
    }

    private fun stopGpsListening() {
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        timeoutRunnable = null
        gpsListener?.let {
            try { locationManager.removeUpdates(it) } catch (_: Exception) {}
        }
        gpsListener = null
    }

    private fun sendSmsOnce(to: String, text: String) {
        if (replied) return
        replied = true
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
            Log.e("LocationService", "Failed to send SMS", e)
        }
    }

    private fun buildNotification(): Notification {
        val channelId = "find_my_phone_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Find My Phone", NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Find My Phone")
            .setContentText("Locating device (GPS)...")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        stopGpsListening()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_SENDER = "extra_sender"
        private const val NOTIFICATION_ID = 42
        // Cold GPS fix without A-GPS assistance data can genuinely take this long
        private const val GPS_TIMEOUT_MS = 90_000L
    }
}
