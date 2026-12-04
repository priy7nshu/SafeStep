package com.safestep.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Lets a blind user start SafeStep without looking at the screen:
 * press Volume Up and Volume Down together.
 *
 * Android only lets an app see the volume buttons while another app is on
 * screen through an accessibility service, so the user enables this once in
 * Settings -> Accessibility.
 *
 * The switch in the app can turn it off, but it is ON by default.
 */
class KeyTriggerService : AccessibilityService() {

    private var lastUpAt = 0L
    private var lastDownAt = 0L

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (!Prefs(this).getBool(Prefs.TRIGGER_VOLUME, true)) return false

        val now = SystemClock.elapsedRealtime()
        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (now - lastDownAt < 700L) {
                    lastDownAt = 0L
                    openApp()
                    return true
                }
                lastUpAt = now
            }

            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (now - lastUpAt < 700L) {
                    lastUpAt = 0L
                    openApp()
                    return true
                }
                lastDownAt = now
            }
        }
        return false
    }

    private fun openApp() {
        GlassesService.start(this)
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_FROM_TRIGGER, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { startActivity(intent) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Nothing to observe; this service only filters the volume keys.
    }

    override fun onInterrupt() {
        // Nothing running to interrupt.
    }
}
