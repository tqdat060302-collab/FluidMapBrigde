package com.local.fluidmap

import android.app.Notification
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap

class MapsNotificationListener : NotificationListenerService() {

    private val mapsPkg = "com.google.android.apps.maps"
    private var activeNavKey: String? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            activeNotifications?.forEach { processPosted(it) }
        } catch (_: Exception) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) processPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == mapsPkg && sbn.key == activeNavKey) {
            activeNavKey = null
            if (NavStateBus.lastData?.isMock != true) {
                NavStateBus.post(null)
            }
        }
    }

    private fun processPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != mapsPkg) return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notif.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        val text = (if (!bigText.isNullOrEmpty()) bigText else extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()).orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        if (title.isEmpty() && text.isEmpty()) return

        val actionsText = notif.actions
            ?.joinToString(" ") { it.title?.toString().orEmpty() }
            ?.lowercase()
            .orEmpty()
        val hasExitAction = "exit" in actionsText || "thoát" in actionsText ||
            "stop" in actionsText || "dừng" in actionsText || "cancel" in actionsText
        val isNavCategory = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            notif.category == Notification.CATEGORY_NAVIGATION
        val isOngoingNav = sbn.isOngoing || (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val looksLikeNav = isNavCategory || hasExitAction || (isOngoingNav && (NavParser.hasDistance("$title $text") || subText.isNotEmpty()))

        if (!looksLikeNav) return

        activeNavKey = sbn.key

        val iconBitmap: Bitmap? = try {
            notif.getLargeIcon()?.loadDrawable(this)?.toBitmap(96, 96)
        } catch (_: Exception) {
            null
        }

        val instruction = when {
            text.isNotEmpty() && title.isNotEmpty() && !NavParser.hasDistance(text) && NavParser.hasDistance(title) -> text
            text.isNotEmpty() -> text
            else -> title
        }

        val data = NavData(
            distanceText = NavParser.extractCompactDistance(title, text),
            instruction = instruction,
            metaText = subText,
            shortEta = NavParser.extractShortEta(subText),
            turnType = NavParser.parseTurnType("$title $text"),
            iconBitmap = iconBitmap,
            contentIntent = notif.contentIntent,
            isMock = false
        )

        NavStateBus.post(data)

        if (Settings.canDrawOverlays(this)) {
            val serviceIntent = Intent(this, NavPillService::class.java)
            try {
                ContextCompat.startForegroundService(this, serviceIntent)
            } catch (_: Exception) {
                try {
                    startService(serviceIntent)
                } catch (_: Exception) {
                }
            }
        }
    }
}

