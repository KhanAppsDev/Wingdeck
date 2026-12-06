package com.wingdeck

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/** Optional. Only used to perform Back / Recents / Notifications from the deck buttons. */
class DeckAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object {
        @Volatile var instance: DeckAccessibilityService? = null
        /** Returns false if the service isn't enabled. */
        fun global(action: Int): Boolean = instance?.performGlobalAction(action) ?: false
    }
}
