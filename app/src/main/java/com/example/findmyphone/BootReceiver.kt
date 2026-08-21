package com.example.findmyphone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The SmsReceiver is a manifest-registered receiver, so it works even after
 * reboot without this. This class exists mainly as a hook if you later want
 * to run any boot-time setup (it currently does nothing but keeps the
 * receiver declared in the manifest valid).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // No-op: SmsReceiver is already registered in the manifest and will
        // work after boot without any extra action here.
    }
}
