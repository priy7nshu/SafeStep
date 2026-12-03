package com.safestep.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * After a phone restart, bring the SafeStep service back up so the app keeps
 * watching the link and the battery without the user opening it.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null) return
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        GlassesService.start(context)
    }
}
