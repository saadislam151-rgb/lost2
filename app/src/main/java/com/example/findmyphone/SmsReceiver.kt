package com.example.findmyphone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Fires on every incoming SMS. Every command must start with the exact
 * secret keyword — plain "RING" or "RING STOP" from a stranger does nothing.
 *
 * Recognized message bodies (keyword = whatever you set in the app):
 *   "<keyword>"            -> locate device, text back a maps link
 *   "<keyword> RING"       -> play a loud alarm-stream sound
 *   "<keyword> RING STOP"  -> stop the sound
 *
 * IMPORTANT: only install this on a device you own. Anyone who knows the
 * keyword can trigger these, so treat it like a password (long, random,
 * not something guessable like "find" or "1234").
 */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val prefs = Prefs(context)
        val keyword = prefs.getKeyword()
        if (keyword.isBlank()) return // not configured yet

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        var matched = false

        for (msg in messages) {
            val body = msg.messageBody?.trim() ?: continue
            val sender = msg.originatingAddress ?: continue

            if (!body.startsWith(keyword, ignoreCase = false)) continue

            val remainder = body.removePrefix(keyword).trim().uppercase()

            when (remainder) {
                "" -> {
                    Log.d("SmsReceiver", "Location command matched")
                    startLocationService(context, sender)
                    matched = true
                }
                "RING" -> {
                    Log.d("SmsReceiver", "Ring-start command matched")
                    startRingService(context, RingService.ACTION_START, sender)
                    matched = true
                }
                "RING STOP" -> {
                    Log.d("SmsReceiver", "Ring-stop command matched")
                    startRingService(context, RingService.ACTION_STOP, sender)
                    matched = true
                }
                else -> {
                    // starts with keyword but isn't a recognized command; ignore
                }
            }
        }

        if (matched && isOrderedBroadcast) abortBroadcast()
    }

    private fun startLocationService(context: Context, sender: String) {
        val serviceIntent = Intent(context, LocationService::class.java).apply {
            putExtra(LocationService.EXTRA_SENDER, sender)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(context, serviceIntent)
        } else {
            context.startService(serviceIntent)
        }
    }

    private fun startRingService(context: Context, action: String, sender: String) {
        val serviceIntent = Intent(context, RingService::class.java).apply {
            this.action = action
            putExtra(RingService.EXTRA_SENDER, sender)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(context, serviceIntent)
        } else {
            context.startService(serviceIntent)
        }
    }
}
