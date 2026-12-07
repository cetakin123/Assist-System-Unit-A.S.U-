package com.example.device

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CapturedNotification(
    val packageName: String,
    val title: String,
    val text: String,
    val timestamp: Long
)

class AndeeNotificationListener : NotificationListenerService() {

    companion object {
        private val _recentNotifications = MutableStateFlow<List<CapturedNotification>>(emptyList())
        val recentNotifications: StateFlow<List<CapturedNotification>> = _recentNotifications.asStateFlow()

        fun summarizeRecent(): String {
            val hubSummary = NotificationActionHub.formatNotificationsForPrompt(maxCount = 8)
            if (!hubSummary.startsWith("Belum ada")) return hubSummary
            val items = _recentNotifications.value
            if (items.isEmpty()) return "Belum ada notifikasi baru yang terekam."
            return items.take(8).joinToString("\n") {
                "- [${it.packageName.substringAfterLast('.')}] ${it.title}: ${it.text}"
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) return
        val notif = sbn.notification ?: return
        NotificationActionHub.recordNotification(
            context = applicationContext,
            packageName = sbn.packageName,
            notification = notif,
            timestamp = sbn.postTime
        )
        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val entry = CapturedNotification(
            packageName = sbn.packageName,
            title = title.ifEmpty { "Notifikasi" },
            text = text,
            timestamp = sbn.postTime
        )
        _recentNotifications.value = (listOf(entry) + _recentNotifications.value).take(15)
    }
}
