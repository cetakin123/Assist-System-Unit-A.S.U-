package com.example.device

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.example.core.ToolExecutionResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class NotificationQuickAction(
    val label: String,
    val actionIntent: PendingIntent?,
    val remoteInputs: Array<RemoteInput>?
) {
    val supportsInlineReply: Boolean
        get() = !remoteInputs.isNullOrEmpty()
}

data class DetectedNotification(
    val id: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val subText: String = "",
    val timestamp: Long,
    val contentIntent: PendingIntent? = null,
    val actions: List<NotificationQuickAction> = emptyList(),
    val geminiSummary: String? = null,
    val urgency: String? = null,
    val isActedOn: Boolean = false
)

/**
 * Central hub storing notifications detected via AndeeAccessibilityService
 * (TYPE_NOTIFICATION_STATE_CHANGED) and AndeeNotificationListener, including
 * live PendingIntent / RemoteInput quick actions and Gemini summaries.
 */
object NotificationActionHub {

    private const val MAX_NOTIFICATIONS = 20
    private const val DEDUPE_WINDOW_MS = 12_000L

    private val _notifications = MutableStateFlow<List<DetectedNotification>>(emptyList())
    val notifications: StateFlow<List<DetectedNotification>> = _notifications.asStateFlow()

    private val _latestNotification = MutableStateFlow<DetectedNotification?>(null)
    val latestNotification: StateFlow<DetectedNotification?> = _latestNotification.asStateFlow()

    fun recordNotification(
        context: Context,
        packageName: String,
        notification: Notification,
        timestamp: Long = System.currentTimeMillis()
    ): DetectedNotification? {
        if (packageName.isBlank() || packageName == context.packageName) return null

        // Skip persistent foreground/ongoing system notifications (e.g. battery, VPN, media player bar)
        val flags = notification.flags
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        ) {
            return null
        }

        val extras = notification.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val normalText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val bodyText = bigText.ifBlank { normalText }

        if (title.isBlank() && bodyText.isBlank()) return null

        // Ignore silent group summary shells with no real body
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0 && bodyText.isBlank()) {
            return null
        }

        val appName = resolveAppName(context, packageName)
        val actions = extractQuickActions(notification)

        val current = _notifications.value
        val duplicate = current.firstOrNull { existing ->
            existing.packageName == packageName &&
                existing.title == title.ifBlank { appName } &&
                existing.text == bodyText &&
                (timestamp - existing.timestamp) < DEDUPE_WINDOW_MS
        }
        if (duplicate != null) {
            return null
        }

        val entry = DetectedNotification(
            id = UUID.randomUUID().toString().take(8),
            packageName = packageName,
            appName = appName,
            title = title.ifBlank { appName },
            text = bodyText,
            subText = subText,
            timestamp = timestamp,
            contentIntent = notification.contentIntent,
            actions = actions
        )

        val updated = (listOf(entry) + current).take(MAX_NOTIFICATIONS)
        _notifications.value = updated
        _latestNotification.value = entry
        return entry
    }

    fun recordFallbackTextNotification(
        context: Context,
        packageName: String,
        lines: List<CharSequence>,
        timestamp: Long = System.currentTimeMillis()
    ): DetectedNotification? {
        if (packageName.isBlank() || packageName == context.packageName) return null
        if (packageName == "com.android.systemui" || packageName == "android") return null

        val cleaned = lines.map { it.toString().trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return null

        val appName = resolveAppName(context, packageName)
        val title = cleaned.firstOrNull().orEmpty().ifBlank { appName }
        val body = cleaned.drop(1).joinToString(" • ")

        val current = _notifications.value
        val duplicate = current.firstOrNull { existing ->
            existing.packageName == packageName &&
                existing.title == title &&
                existing.text == body &&
                (timestamp - existing.timestamp) < DEDUPE_WINDOW_MS
        }
        if (duplicate != null) return null

        val entry = DetectedNotification(
            id = UUID.randomUUID().toString().take(8),
            packageName = packageName,
            appName = appName,
            title = title,
            text = body,
            timestamp = timestamp
        )
        _notifications.value = (listOf(entry) + current).take(MAX_NOTIFICATIONS)
        _latestNotification.value = entry
        return entry
    }

    fun updateSummary(notificationId: String, summary: String, urgency: String? = null) {
        val updatedList = _notifications.value.map { item ->
            if (item.id == notificationId) {
                item.copy(geminiSummary = summary, urgency = urgency ?: item.urgency)
            } else {
                item
            }
        }
        _notifications.value = updatedList
        val currentLatest = _latestNotification.value
        if (currentLatest?.id == notificationId) {
            _latestNotification.value = currentLatest.copy(
                geminiSummary = summary,
                urgency = urgency ?: currentLatest.urgency
            )
        }
    }

    fun markActedOn(notificationId: String) {
        val updatedList = _notifications.value.map { item ->
            if (item.id == notificationId) item.copy(isActedOn = true) else item
        }
        _notifications.value = updatedList
        val currentLatest = _latestNotification.value
        if (currentLatest?.id == notificationId) {
            _latestNotification.value = currentLatest.copy(isActedOn = true)
        }
    }

    fun findTargetNotification(targetQuery: String?): DetectedNotification? {
        val list = _notifications.value
        if (list.isEmpty()) return null
        val q = targetQuery?.trim()?.lowercase().orEmpty()
        if (q.isBlank()) {
            return list.firstOrNull { !it.isActedOn } ?: list.first()
        }
        return list.firstOrNull { item ->
            item.id.equals(q, ignoreCase = true) ||
                item.appName.lowercase().contains(q) ||
                item.packageName.lowercase().contains(q) ||
                item.title.lowercase().contains(q) ||
                item.text.lowercase().contains(q)
        } ?: list.firstOrNull { !it.isActedOn } ?: list.first()
    }

    suspend fun executeQuickAction(
        context: Context,
        actionQuery: String,
        replyText: String? = null,
        targetQuery: String? = null
    ): ToolExecutionResult {
        val target = findTargetNotification(targetQuery)
            ?: return ToolExecutionResult.Failure(
                "Belum ada notifikasi yang terdeteksi untuk menjalankan aksi '$actionQuery'."
            )

        val normalizedAction = normalizeNotificationActionType(actionQuery)

        // 1. Handle Reply via Notification.Action RemoteInput
        if (normalizedAction == "reply") {
            val cleanReply = replyText?.trim().orEmpty()
            if (cleanReply.isBlank()) {
                return ToolExecutionResult.Failure(
                    "Kalimat balasan untuk ${target.title} (${target.appName}) belum disebutkan. Ucapkan pesan balasannya."
                )
            }
            val replyAction = target.actions.firstOrNull { it.supportsInlineReply }
                ?: target.actions.firstOrNull { matchesActionLabel(it.label, "reply") }

            if (replyAction?.actionIntent != null && !replyAction.remoteInputs.isNullOrEmpty()) {
                val sent = runCatching {
                    val fillIntent = Intent()
                    val bundle = Bundle()
                    replyAction.remoteInputs.forEach { remoteInput ->
                        bundle.putCharSequence(remoteInput.resultKey, cleanReply)
                    }
                    RemoteInput.addResultsToIntent(replyAction.remoteInputs, fillIntent, bundle)
                    replyAction.actionIntent.send(context, 0, fillIntent)
                    true
                }.getOrDefault(false)

                if (sent) {
                    markActedOn(target.id)
                    return ToolExecutionResult.Success(
                        "Balasan \"$cleanReply\" berhasil dikirim ke ${target.title} (${target.appName})."
                    )
                }
            }

            // Fallback via AccessibilityService notification shade UI
            val accService = AndeeAccessibilityService.instance
            if (accService != null && accService.performNotificationShadeAction(target, "reply", cleanReply)) {
                markActedOn(target.id)
                return ToolExecutionResult.Success(
                    "Balasan \"$cleanReply\" dikirim via panel notifikasi ke ${target.title} (${target.appName})."
                )
            }

            return ToolExecutionResult.Failure(
                "Notifikasi dari ${target.appName} (${target.title}) tidak menyediakan aksi balas langsung."
            )
        }

        // 2. Handle Open notification
        if (normalizedAction == "open") {
            val opened = runCatching {
                target.contentIntent?.send()
                target.contentIntent != null
            }.getOrDefault(false)
            if (opened) {
                markActedOn(target.id)
                return ToolExecutionResult.Success("Membuka notifikasi dari ${target.appName} (${target.title}).")
            }
        }

        // 3. Handle matching PendingIntent button (Archive, Mark as Read, Delete, Like, custom label)
        val matchedAction = target.actions.firstOrNull { act ->
            matchesActionLabel(act.label, normalizedAction) ||
                act.label.contains(actionQuery.trim(), ignoreCase = true)
        }
        if (matchedAction?.actionIntent != null) {
            val executed = runCatching {
                matchedAction.actionIntent.send()
                true
            }.getOrDefault(false)
            if (executed) {
                markActedOn(target.id)
                return ToolExecutionResult.Success(
                    "Aksi '${matchedAction.label}' berhasil dijalankan pada notifikasi ${target.title} (${target.appName})."
                )
            }
        }

        // 4. Accessibility Notification Shade UI fallback (click button or swipe to archive/dismiss)
        val accService = AndeeAccessibilityService.instance
        if (accService != null && accService.performNotificationShadeAction(target, normalizedAction, replyText)) {
            markActedOn(target.id)
            return ToolExecutionResult.Success(
                "Aksi '$normalizedAction' berhasil dijalankan pada notifikasi ${target.title} (${target.appName})."
            )
        }

        val available = if (target.actions.isEmpty()) "tidak ada tombol aksi khusus"
        else target.actions.joinToString(", ") { it.label }
        return ToolExecutionResult.Failure(
            "Aksi '$actionQuery' gagal dijalankan pada ${target.title} (${target.appName}). Aksi tersedia: $available."
        )
    }

    fun formatNotificationsForPrompt(
        items: List<DetectedNotification> = _notifications.value,
        maxCount: Int = 5
    ): String {
        if (items.isEmpty()) return "Belum ada notifikasi baru yang terdeteksi."
        return items.take(maxCount).mapIndexed { index, item ->
            val actionsText = if (item.actions.isEmpty()) {
                "Buka, Tutup"
            } else {
                item.actions.joinToString(", ") { act ->
                    if (act.supportsInlineReply) "${act.label} (inline-reply)" else act.label
                }
            }
            val summaryPart = if (!item.geminiSummary.isNullOrBlank()) {
                " | Ringkasan Gemini: ${item.geminiSummary}"
            } else ""
            val statusPart = if (item.isActedOn) " [SUDAH DITINDAKLANJUTI]" else ""
            "${index + 1}. [id=${item.id}] ${item.appName} — ${item.title}: ${item.text.ifBlank { item.subText }}$summaryPart | Aksi: [$actionsText]$statusPart"
        }.joinToString("\n")
    }

    fun normalizeNotificationActionType(rawAction: String): String {
        val clean = rawAction.trim().lowercase()
        return when {
            clean in setOf("reply", "balas", "jawab", "respond", "kirim_balasan", "komentar", "comment") ||
                clean.contains("reply") || clean.contains("balas") -> "reply"
            clean in setOf("archive", "arsip", "arsipkan", "mark_done", "selesai", "done") ||
                clean.contains("archive") || clean.contains("arsip") -> "archive"
            clean in setOf("mark_read", "mark as read", "read", "tandai", "dibaca", "sudah dibaca") ||
                clean.contains("read") || clean.contains("baca") -> "mark_read"
            clean in setOf("delete", "hapus", "trash", "discard", "buang") ||
                clean.contains("delete") || clean.contains("hapus") -> "delete"
            clean in setOf("dismiss", "tutup", "abaikan", "clear", "hilangkan") ||
                clean.contains("dismiss") || clean.contains("tutup") || clean.contains("abaikan") -> "dismiss"
            clean in setOf("open", "buka", "lihat", "view") ||
                clean.contains("open") || clean.contains("buka") -> "open"
            else -> clean
        }
    }

    fun matchesActionLabel(label: String, normalizedAction: String): Boolean {
        val l = label.trim().lowercase()
        return when (normalizedAction) {
            "reply" -> l.contains("reply") || l.contains("balas") || l.contains("jawab") || l.contains("respond")
            "archive" -> l.contains("archive") || l.contains("arsip") || l.contains("done") || l.contains("selesai")
            "mark_read" -> l.contains("read") || l.contains("baca") || l.contains("tandai")
            "delete" -> l.contains("delete") || l.contains("hapus") || l.contains("trash") || l.contains("discard")
            "dismiss" -> l.contains("dismiss") || l.contains("tutup") || l.contains("abaikan") || l.contains("clear")
            "open" -> l.contains("open") || l.contains("buka")
            else -> l.contains(normalizedAction)
        }
    }

    private fun extractQuickActions(notification: Notification): List<NotificationQuickAction> {
        val rawActions = notification.actions ?: return emptyList()
        return rawActions.mapNotNull { act ->
            val label = act.title?.toString()?.trim().orEmpty()
            if (label.isBlank()) return@mapNotNull null
            NotificationQuickAction(
                label = label,
                actionIntent = act.actionIntent,
                remoteInputs = act.remoteInputs
            )
        }
    }

    private fun resolveAppName(context: Context, packageName: String): String {
        return runCatching {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        }.getOrElse {
            packageName.substringAfterLast('.')
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
    }
}
