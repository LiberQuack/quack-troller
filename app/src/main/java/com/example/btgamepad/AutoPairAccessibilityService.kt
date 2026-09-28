package com.example.btgamepad

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.os.Parcelable
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class AutoPairAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "AutoPairAccessibilityService"
        
        // Multi-language fallback keywords for Bluetooth pairing confirmation
        private val PAIR_KEYWORDS = listOf(
            // English
            "Pair", "Connect", "OK", "Yes",
            // Portuguese / Spanish
            "Parear", "Conectar", "Emparejar", "Sim", "Sí",
            // German
            "Koppeln", "Verbinden", "Ja",
            // French
            "Associer", "Connecter", "Oui",
            // Italian
            "Accoppia", "Connetti",
            // Asian locales
            "ペア設定", "配对", "配對", "페어링"
        )

        // Universal resource IDs (completely independent of language)
        private val TARGET_VIEW_IDS = listOf(
            "android:id/button1",
            "com.android.settings:id/button1",
            "com.samsung.android.settings:id/button1",
            "com.android.systemui:id/action_button",
            "com.android.bluetooth:id/positive_button"
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        // 1. If it's a notification from Bluetooth or SystemUI, check for Notification Actions
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val parcelableData: Parcelable? = event.parcelableData
            if (parcelableData is Notification) {
                try {
                    val actions = parcelableData.actions
                    if (actions != null) {
                        for (action in actions) {
                            val title = action.title?.toString() ?: ""
                            if (PAIR_KEYWORDS.any { keyword -> title.contains(keyword, ignoreCase = true) }) {
                                DebugLogManager.i(TAG, "Auto-triggering pairing notification action: '$title'")
                                action.actionIntent.send()
                                return
                            }
                        }
                    }
                } catch (e: Exception) {
                    DebugLogManager.w(TAG, "Error handling notification action: ${e.message}")
                }
            }
        }

        // 2. Window / View hierarchy inspection (handles full dialogs and popups)
        val rootNode = rootInActiveWindow ?: return

        // A. Primary check: Universal language-independent resource IDs
        for (viewId in TARGET_VIEW_IDS) {
            val nodes = rootNode.findAccessibilityNodeInfosByViewId(viewId)
            for (node in nodes) {
                if (node.isClickable && node.isEnabled) {
                    DebugLogManager.i(TAG, "Auto-clicking pair button via resource ID: $viewId (text='${node.text}')")
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return
                }
            }
        }

        // B. Secondary check: Multi-language keywords
        for (keyword in PAIR_KEYWORDS) {
            val nodes = rootNode.findAccessibilityNodeInfosByText(keyword)
            for (node in nodes) {
                if (node.isClickable && node.isEnabled) {
                    DebugLogManager.i(TAG, "Auto-clicking pair button via keyword '$keyword' (text='${node.text}')")
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return
                }
            }
        }
    }

    override fun onInterrupt() {}
}
