package com.lusystem.game.net

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts the always-on server link after device reboot (when enabled). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            LinkService.startIfEnabled(context.applicationContext)
        }
    }
}
