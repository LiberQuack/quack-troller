package com.example.btgamepad

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class AutoPairAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

        val rootNode = rootInActiveWindow ?: return

        // Search for standard Android OS "Pair" button targets in English, Portuguese, etc.
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        candidates.addAll(rootNode.findAccessibilityNodeInfosByText("Pair"))
        candidates.addAll(rootNode.findAccessibilityNodeInfosByText("Parear"))
        candidates.addAll(rootNode.findAccessibilityNodeInfosByText("Conectar"))
        candidates.addAll(rootNode.findAccessibilityNodeInfosByText("OK"))
        candidates.addAll(rootNode.findAccessibilityNodeInfosByViewId("android:id/button1"))

        for (node in candidates) {
            if (node.isClickable && node.isEnabled) {
                DebugLogManager.i("AutoPairAccessibilityService", "Auto-clicking pair confirmation button")
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                break
            }
        }
    }

    override fun onInterrupt() {}
}
