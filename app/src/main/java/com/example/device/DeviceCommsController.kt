package com.example.device

import android.content.Context
import com.example.core.AgentBrain
import com.example.core.AgentToolCall
import com.example.core.OverlayDecision
import com.example.core.ToolExecutionResult
import com.example.core.TurnTrigger
import com.example.data.AndeeRepository
import com.example.data.AndeeSettings

/**
 * Mirrors kuafuai/andee's DeviceCommsController:
 * Enforces explicit ensurePermission() checks and hardcoded security boundaries
 * before executing any device, vault, or memory tool.
 */
class DeviceCommsController(
    private val context: Context,
    private val permissions: PermissionsController,
    private val repository: AndeeRepository,
    private val onSpeakRequested: (String) -> Unit,
    private val brain: AgentBrain = AgentBrain(),
    private val settingsProvider: () -> AndeeSettings = { AndeeSettings() },
    private val onRequestOverlayConfirmation: suspend (
        title: String,
        message: String,
        confirmLabel: String
    ) -> OverlayDecision = { _, _, _ -> OverlayDecision.Confirmed },
    private val onHeadsetModeCommand: (action: String, activeSensing: Boolean?) -> String = { _, _ ->
        "Mode headset diperbarui."
    },
    private val onSetPostalLocation: suspend (postalCode: String, countryCode: String) -> Result<PostalLocationResult> = { postal, country ->
        TimeLocationReferenceHelper.resolvePostalCodeLocation(postal, country).onSuccess { loc ->
            val coordNote = if (loc.approximateLat != null && loc.approximateLon != null) {
                " | perkiraan: ${loc.approximateLat}, ${loc.approximateLon}"
            } else ""
            repository.replacePinnedReferenceMemory(
                title = "Referensi Lokasi & Kode Pos Pengguna",
                content = "Kode pos ${loc.postalCode} (${loc.displaySummary}, zona ${loc.inferredTimeZoneId}, sumber ${loc.sourceLabel}$coordNote).",
                category = "Referensi"
            )
        }
    },
    private val onSyncGpsLocation: suspend () -> Result<GpsLocationSyncResult> = {
        DeviceLocationSyncHelper.detectCurrentLocation(context)
    }
) {
    /**
     * AI boleh merujuk elemen dengan nomor dari snapshot: `index="12"`, `query="#12"`, atau `[12]`.
     * Argumen angka (`index`, `element`, `target_index`, `from_index`, `to_index`) diubah menjadi
     * bentuk "#12" pada argumen teks yang dipakai tool, sehingga semua tool lama ikut mendukung.
     */
    private fun normalizeElementRefArgs(call: AgentToolCall): AgentToolCall {
        val args = call.arguments
        val refKeys = listOf("index", "element", "element_index", "target_index", "from_index", "to_index")
        if (refKeys.none { !args[it].isNullOrBlank() }) return call
        fun ref(key: String): String? = args[key]?.trim()?.removePrefix("#")?.removeSurrounding("[", "]")
            ?.toIntOrNull()?.takeIf { it > 0 }?.let { "#$it" }

        val updated = args.toMutableMap()
        val mainRef = ref("index") ?: ref("element") ?: ref("element_index")
        when (call.toolName) {
            "tap_node", "long_press", "scroll_and_tap" ->
                if (mainRef != null) updated["query"] = mainRef
            "type_text", "fill_secret" -> {
                val t = ref("target_index") ?: mainRef
                if (t != null) updated["target"] = t
            }
            "drag_node" -> {
                ref("from_index")?.let { updated["from_query"] = it }
                ref("to_index")?.let { updated["to_query"] = it }
            }
        }
        return call.copy(arguments = updated)
    }

    private fun isElementRef(query: String?): Boolean =
        query?.trim()?.let { it.startsWith("#") || (it.startsWith("[") && it.endsWith("]")) } == true

    private fun staleRefMessage(query: String): String =
        "Elemen $query sudah tidak ada/berubah di layar (nomor elemen hanya berlaku untuk snapshot terakhir). " +
            "Baca kondisi layar terbaru lalu pilih nomor yang baru."

    suspend fun executeTool(rawCall: AgentToolCall, trigger: TurnTrigger): ToolExecutionResult {
        val call = normalizeElementRefArgs(rawCall)
        return when (call.toolName) {
            "read_screen" -> ensureAccessibility { service ->
                ToolExecutionResult.Success(service.readScreenSnapshot(publishIndex = true))
            }

            "tap_node" -> ensureAccessibility { service ->
                val query = call.arguments["query"].orEmpty()
                val described = service.describeElementRef(query) ?: "'$query'"
                if (query.isBlank()) {
                    ToolExecutionResult.Failure("Parameter 'query' wajib diisi untuk tap_node.")
                } else if (service.tapNode(query)) {
                    ToolExecutionResult.Success("Berhasil mengetuk elemen $described.")
                } else if (isElementRef(query)) {
                    ToolExecutionResult.Failure(staleRefMessage(query))
                } else {
                    ToolExecutionResult.Failure("Elemen '$query' tidak ditemukan di layar.")
                }
            }

            "tap_xy" -> ensureAccessibility { service ->
                val x = call.arguments["x"]?.toFloatOrNull()
                val y = call.arguments["y"]?.toFloatOrNull()
                if (x == null || y == null) {
                    ToolExecutionResult.Failure("Koordinat x dan y tidak valid.")
                } else if (service.tapAt(x, y)) {
                    ToolExecutionResult.Success("Berhasil mengetuk koordinat ($x, $y).")
                } else {
                    ToolExecutionResult.Failure("Gagal mengetuk koordinat ($x, $y).")
                }
            }

            "long_press" -> ensureAccessibility { service ->
                val query = call.arguments["query"] ?: call.arguments["target"].orEmpty()
                val x = call.arguments["x"]?.toFloatOrNull()
                val y = call.arguments["y"]?.toFloatOrNull()
                when {
                    query.isNotBlank() -> {
                        val described = service.describeElementRef(query) ?: "'$query'"
                        if (service.longPressNode(query)) {
                            ToolExecutionResult.Success("Berhasil menahan sentuhan pada $described.")
                        } else if (isElementRef(query)) {
                            ToolExecutionResult.Failure(staleRefMessage(query))
                        } else {
                            ToolExecutionResult.Failure("Elemen '$query' tidak ditemukan untuk long press.")
                        }
                    }
                    x != null && y != null -> {
                        if (service.longPressAt(x, y)) {
                            ToolExecutionResult.Success("Berhasil long press pada koordinat ($x, $y).")
                        } else {
                            ToolExecutionResult.Failure("Gagal long press pada koordinat ($x, $y).")
                        }
                    }
                    else -> ToolExecutionResult.Failure("Isi 'query' atau koordinat 'x' dan 'y' untuk long_press.")
                }
            }

            "drag_drop" -> ensureAccessibility { service ->
                val fromPair = parsePointPair(call.arguments["from"])
                val toPair = parsePointPair(call.arguments["to"])
                val sx = call.arguments["start_x"]?.toFloatOrNull() ?: fromPair?.first
                val sy = call.arguments["start_y"]?.toFloatOrNull() ?: fromPair?.second
                val ex = call.arguments["end_x"]?.toFloatOrNull() ?: toPair?.first
                val ey = call.arguments["end_y"]?.toFloatOrNull() ?: toPair?.second
                if (sx == null || sy == null || ex == null || ey == null) {
                    ToolExecutionResult.Failure("Koordinat drag_drop wajib lengkap (start_x, start_y, end_x, end_y atau from='x,y', to='x,y').")
                } else if (service.dragDrop(sx, sy, ex, ey)) {
                    ToolExecutionResult.Success("Berhasil drag & drop dari ($sx, $sy) ke ($ex, $ey).")
                } else {
                    ToolExecutionResult.Failure("Gagal melakukan drag & drop.")
                }
            }

            "drag_node" -> ensureAccessibility { service ->
                val fromQuery = call.arguments["from_query"]
                    ?: call.arguments["from"]
                    ?: call.arguments["source"]
                    ?: ""
                val toQuery = call.arguments["to_query"]
                    ?: call.arguments["to"]
                    ?: call.arguments["target"]
                    ?: ""
                if (fromQuery.isBlank() || toQuery.isBlank()) {
                    ToolExecutionResult.Failure("Parameter 'from_query' dan 'to_query' wajib diisi.")
                } else if (service.dragNode(fromQuery, toQuery)) {
                    ToolExecutionResult.Success("Berhasil menyeret '$fromQuery' ke '$toQuery'.")
                } else {
                    ToolExecutionResult.Failure("Gagal menyeret '$fromQuery' ke '$toQuery' (elemen tidak ditemukan).")
                }
            }

            "swipe" -> ensureAccessibility { service ->
                val fromPair = parsePointPair(call.arguments["from"])
                val toPair = parsePointPair(call.arguments["to"])
                val sx = call.arguments["start_x"]?.toFloatOrNull() ?: fromPair?.first
                val sy = call.arguments["start_y"]?.toFloatOrNull() ?: fromPair?.second
                val ex = call.arguments["end_x"]?.toFloatOrNull() ?: toPair?.first
                val ey = call.arguments["end_y"]?.toFloatOrNull() ?: toPair?.second
                if (sx == null || sy == null || ex == null || ey == null) {
                    ToolExecutionResult.Failure("Koordinat swipe wajib lengkap (start_x, start_y, end_x, end_y).")
                } else if (service.swipe(sx, sy, ex, ey)) {
                    ToolExecutionResult.Success("Berhasil mengusap layar dari ($sx, $sy) ke ($ex, $ey).")
                } else {
                    ToolExecutionResult.Failure("Gagal mengusap layar.")
                }
            }

            "type_text" -> ensureAccessibility { service ->
                val text = call.arguments["text"].orEmpty()
                val target = call.arguments["target"]
                val submit = call.arguments["submit"]?.equals("true", ignoreCase = true) == true ||
                    call.arguments["submit"] == "1"
                if (text.isBlank()) {
                    ToolExecutionResult.Failure("Parameter 'text' tidak boleh kosong.")
                } else if (service.typeText(text, target, submit)) {
                    val suffix = if (submit) " dan mengirim/Enter otomatis." else "."
                    val readback = when (service.lastTypedReadback) {
                        true -> " Isi kolom sudah dicek: cocok."
                        false -> " PERINGATAN: isi kolom setelah diketik TIDAK cocok dengan teks yang diminta — periksa layar sebelum mengirim."
                        null -> ""
                    }
                    ToolExecutionResult.Success("Berhasil menulis teks otomatis$suffix$readback")
                } else {
                    ToolExecutionResult.Failure("Tidak ada kolom input aktif yang ditemukan.")
                }
            }

            "fill_secret" -> {
                // Hardcoded security barrier: never allow vault access on notification or heartbeat turns.
                if (trigger == TurnTrigger.NOTIFICATION_EVENT ||
                    trigger == TurnTrigger.HEARTBEAT_TASK
                ) {
                    return ToolExecutionResult.BlockedSecurity(
                        "Akses Vault diblokir otomatis pada giliran ${trigger.name}."
                    )
                }
                ensureAccessibility { service ->
                    val label = call.arguments["label"]
                        ?: call.arguments["vault_label"]
                        ?: call.arguments["name"]
                        ?: ""
                    val target = call.arguments["target"]?.takeIf { it.isNotBlank() }
                    val fillAccountHint = call.arguments["fill_account_hint"]
                        ?.equals("true", ignoreCase = true) == true ||
                        call.arguments["fill_account_hint"] == "1"

                    if (label.isBlank()) {
                        ToolExecutionResult.Failure("Label Vault wajib diisi.")
                    } else {
                        val activePkg = AndeeAccessibilityService.lastActivePackage.value
                        val vaultInfo = repository.getVaultLabelInfo(label, activePkg)
                        val resolvedLabel = vaultInfo?.label ?: label.trim()
                        val secretValue = repository.resolveSecretValueForExecution(resolvedLabel, activePkg)
                        if (secretValue == null) {
                            ToolExecutionResult.Failure("Kredensial '$label' tidak ditemukan di Vault.")
                        } else {
                            val accountHint = vaultInfo?.accountHint?.takeIf { it.isNotBlank() }
                            val hintFilled = if (fillAccountHint && accountHint != null) {
                                val filled = service.fillAccountHintIfVisible(accountHint)
                                if (filled) kotlinx.coroutines.delay(140L)
                                filled
                            } else false

                            if (service.fillSecretSafely(secretValue, target)) {
                                repository.markVaultSecretUsed(resolvedLabel, activePkg)
                                val activeAppLabel = activePkg
                                    .substringAfterLast('.')
                                    .ifBlank { resolvedLabel }
                                val hintNote = vaultInfo?.accountHint?.takeIf { it.isNotBlank() }
                                    ?.let { " (akun: $it)" }
                                    .orEmpty()
                                repository.upsertLearnedMemory(
                                    title = "Referensi Login: $activeAppLabel",
                                    content = "Untuk login di $activeAppLabel gunakan fill_secret dengan label Vault '$resolvedLabel'$hintNote.",
                                    category = "Referensi",
                                    isPinned = false
                                )
                                val hintInfo = if (hintFilled) " dan petunjuk akun juga diisikan" else ""
                                ToolExecutionResult.Success(
                                    "Kredensial '$resolvedLabel' berhasil diisikan secara aman tanpa diekspos ke AI$hintInfo."
                                )
                            } else {
                                ToolExecutionResult.Failure("Tidak ada kolom sandi/input aktif untuk mengisi '$resolvedLabel'.")
                            }
                        }
                    }
                }
            }

            "save_vault_secret" -> {
                if (trigger == TurnTrigger.NOTIFICATION_EVENT ||
                    trigger == TurnTrigger.HEARTBEAT_TASK
                ) {
                    return ToolExecutionResult.BlockedSecurity(
                        "Penyimpanan ke Vault diblokir otomatis pada giliran ${trigger.name}."
                    )
                }
                val label = (call.arguments["label"]
                    ?: call.arguments["name"]
                    ?: "").trim()
                val accountHint = (call.arguments["account_hint"]
                    ?: call.arguments["account"]
                    ?: call.arguments["username"]
                    ?: "").trim()
                val secret = call.arguments["secret"]
                    ?: call.arguments["password"]
                    ?: call.arguments["pin"]
                    ?: call.arguments["value"]
                    ?: ""
                when {
                    label.isBlank() -> ToolExecutionResult.Failure("Parameter 'label' wajib diisi untuk save_vault_secret.")
                    secret.isBlank() -> ToolExecutionResult.Failure("Parameter 'secret' tidak boleh kosong.")
                    else -> {
                        repository.saveVaultSecret(
                            label = label,
                            accountHint = accountHint,
                            plaintextSecret = secret
                        )
                        val hintSuffix = if (accountHint.isNotBlank()) " (akun: $accountHint)" else ""
                        repository.upsertLearnedMemory(
                            title = "Referensi Vault: $label",
                            content = "Kredensial terenkripsi tersedia di Vault dengan label='$label'$hintSuffix. Gunakan fill_secret saat diminta login.",
                            category = "Referensi",
                            isPinned = false
                        )
                        ToolExecutionResult.Success(
                            "Kredensial '$label'$hintSuffix berhasil dienkripsi dan disimpan ke Vault KeyStore lokal."
                        )
                    }
                }
            }

            "scroll" -> ensureAccessibility { service ->
                val direction = call.arguments["direction"] ?: "down"
                if (service.scroll(direction)) {
                    ToolExecutionResult.Success("Berhasil menggulir ke $direction.")
                } else {
                    ToolExecutionResult.Failure("Gagal menggulir ke $direction.")
                }
            }

            "global_action" -> ensureAccessibility { service ->
                val action = call.arguments["action"].orEmpty()
                if (service.performNavAction(action)) {
                    ToolExecutionResult.Success("Aksi sistem '$action' berhasil dijalankan.")
                } else {
                    ToolExecutionResult.Failure("Aksi sistem '$action' tidak dikenali atau gagal.")
                }
            }

            "system_control" -> {
                val action = call.arguments["action"]
                    ?: call.arguments["setting"]
                    ?: call.arguments["command"]
                    ?: call.arguments.values.firstOrNull()
                    ?: ""
                val value = call.arguments["value"]
                    ?: call.arguments["level"]
                    ?: call.arguments["mode"]
                    ?: call.arguments["state"]
                if (action.isBlank()) {
                    ToolExecutionResult.Failure("Parameter 'action' wajib diisi untuk system_control.")
                } else {
                    val execContext = AndeeAccessibilityService.instance ?: context
                    SystemControlHelper.execute(execContext, action, value)
                }
            }

            "open_app" -> {
                val appName = call.arguments["app_name"]
                    ?: call.arguments["app"]
                    ?: call.arguments["package"]
                    ?: call.arguments["package_name"]
                    ?: call.arguments["name"]
                    ?: call.arguments["query"]
                    ?: call.arguments["target"]
                    ?: call.arguments.values.firstOrNull()
                    ?: ""
                if (appName.isBlank()) {
                    ToolExecutionResult.Failure("Nama aplikasi wajib diisi.")
                } else {
                    val launchContext = AndeeAccessibilityService.instance ?: context
                    val launchResult = AppLauncherHelper.launchApp(launchContext, appName)
                    if (launchResult.launched) {
                        ToolExecutionResult.Success(launchResult.detail)
                    } else {
                        ToolExecutionResult.Failure(launchResult.detail)
                    }
                }
            }

            "web_search" -> {
                val query = call.arguments["query"]
                    ?: call.arguments["q"]
                    ?: call.arguments.values.firstOrNull()
                    ?: ""
                if (query.isBlank()) {
                    ToolExecutionResult.Failure("Kata kunci pencarian web wajib diisi.")
                } else {
                    ToolExecutionResult.Success(WebBrowserTool.searchWeb(query))
                }
            }

            "fetch_webpage" -> {
                val url = call.arguments["url"]
                    ?: call.arguments["link"]
                    ?: call.arguments.values.firstOrNull()
                    ?: ""
                if (url.isBlank()) {
                    ToolExecutionResult.Failure("URL halaman web wajib diisi.")
                } else {
                    ToolExecutionResult.Success(WebBrowserTool.fetchWebPage(url))
                }
            }

            "open_url" -> {
                val url = call.arguments["url"]
                    ?: call.arguments["link"]
                    ?: call.arguments.values.firstOrNull()
                    ?: ""
                if (url.isBlank()) {
                    ToolExecutionResult.Failure("URL tujuan wajib diisi.")
                } else {
                    val launchContext = AndeeAccessibilityService.instance ?: context
                    if (WebBrowserTool.openUrlInBrowser(launchContext, url)) {
                        ToolExecutionResult.Success("Membuka tautan '$url' di browser.")
                    } else {
                        ToolExecutionResult.Failure("Tidak dapat membuka URL '$url' di browser.")
                    }
                }
            }

            "play_youtube" -> {
                val query = call.arguments["query"]
                    ?: call.arguments["song"]
                    ?: call.arguments["title"]
                    ?: call.arguments["video"]
                    ?: call.arguments["q"]
                    ?: call.arguments.values.firstOrNull()
                    ?: ""
                val autoPlay = call.arguments["auto_play"]?.equals("false", ignoreCase = true) != true
                val execContext = AndeeAccessibilityService.instance ?: context
                SmartAppActionsHelper.playYouTube(execContext, query, autoPlay)
            }

            "playstore_install" -> {
                val appName = call.arguments["app_name"]
                    ?: call.arguments["app"]
                    ?: call.arguments["query"]
                    ?: call.arguments["name"]
                    ?: call.arguments.values.firstOrNull()
                    ?: ""
                val autoInstall = call.arguments["auto_install"]?.equals("false", ignoreCase = true) != true
                val execContext = AndeeAccessibilityService.instance ?: context
                SmartAppActionsHelper.installFromPlayStore(execContext, appName, autoInstall)
            }

            "browser_search" -> {
                val query = call.arguments["query"]
                    ?: call.arguments["url"]
                    ?: call.arguments["q"]
                    ?: call.arguments.values.firstOrNull()
                    ?: ""
                val execContext = AndeeAccessibilityService.instance ?: context
                SmartAppActionsHelper.openBrowserAndSearch(execContext, query)
            }

            "scroll_and_tap" -> ensureAccessibility { service ->
                val query = call.arguments["query"]
                    ?: call.arguments["target"]
                    ?: call.arguments.values.firstOrNull()
                    ?: ""
                val direction = call.arguments["direction"] ?: "down"
                if (query.isBlank()) {
                    ToolExecutionResult.Failure("Parameter 'query' wajib diisi untuk scroll_and_tap.")
                } else if (service.scrollAndTap(query, direction)) {
                    ToolExecutionResult.Success("Berhasil menggulir ($direction) dan mengetuk '$query'.")
                } else {
                    ToolExecutionResult.Failure("Elemen '$query' tidak ditemukan setelah menggulir ke $direction.")
                }
            }

            "tap_first_result" -> ensureAccessibility { service ->
                val query = call.arguments["query"]
                    ?: call.arguments["target"]
                    ?: ""
                if (service.tapFirstContentResult(query)) {
                    ToolExecutionResult.Success("Berhasil mengetuk hasil teratas${if (query.isNotBlank()) " untuk '$query'" else ""}.")
                } else {
                    ToolExecutionResult.Failure("Tidak menemukan kartu hasil yang bisa diketuk di layar.")
                }
            }

            "wait_and_read" -> ensureAccessibility { service ->
                val secs = (call.arguments["seconds"]?.toDoubleOrNull() ?: 1.5).coerceIn(0.5, 5.0)
                // Tunggu hingga layar diam (maksimal `seconds`), bukan selalu penuh.
                service.awaitUiIdle(minWaitMs = 300L, quietMs = 400L, maxWaitMs = (secs * 1000).toLong())
                ToolExecutionResult.Success(service.readScreenSnapshot(publishIndex = true))
            }

            "ask_user_confirmation" -> {
                val title = call.arguments["title"].orEmpty().ifBlank { "Konfirmasi A.S.U" }
                val message = call.arguments["message"].orEmpty().ifBlank {
                    "Apakah kamu ingin saya melanjutkan aksi di layar ini?"
                }
                val confirmLabel = call.arguments["confirm_label"].orEmpty().ifBlank { "Ya, Lanjutkan" }
                when (val decision = onRequestOverlayConfirmation(title, message, confirmLabel)) {
                    is OverlayDecision.Confirmed -> ToolExecutionResult.Success(
                        "Pengguna menyetujui konfirmasi pada overlay layar. Lanjutkan tindakan."
                    )
                    is OverlayDecision.FollowUpInstruction -> ToolExecutionResult.Success(
                        "Pengguna memberikan bantuan/instruksi lanjutan lewat overlay: ${decision.instruction}"
                    )
                    is OverlayDecision.Cancelled -> ToolExecutionResult.Failure(
                        "Pengguna membatalkan aksi pada overlay konfirmasi layar."
                    )
                }
            }

            "read_notifications" -> {
                if (!permissions.isAccessibilityEnabled() && !permissions.isNotificationListenerEnabled()) {
                    ToolExecutionResult.Denied(
                        permissionName = "Accessibility Service / Notification Listener",
                        guidance = "Aktifkan Accessibility Service (atau Notification Listener) di tab Karakter & Izin."
                    )
                } else {
                    ToolExecutionResult.Success(NotificationActionHub.formatNotificationsForPrompt(maxCount = 8))
                }
            }

            "summarize_notifications" -> {
                if (!permissions.isAccessibilityEnabled() && !permissions.isNotificationListenerEnabled()) {
                    ToolExecutionResult.Denied(
                        permissionName = "Accessibility Service / Notification Listener",
                        guidance = "Aktifkan Accessibility Service di tab Karakter & Izin agar A.S.U dapat mendeteksi notifikasi masuk."
                    )
                } else {
                    val target = call.arguments["target"]?.trim().orEmpty()
                    val all = NotificationActionHub.notifications.value
                    val filtered = if (target.isBlank()) all else all.filter {
                        it.appName.contains(target, ignoreCase = true) ||
                            it.title.contains(target, ignoreCase = true) ||
                            it.packageName.contains(target, ignoreCase = true)
                    }
                    if (filtered.isEmpty()) {
                        ToolExecutionResult.Success("Belum ada notifikasi masuk yang cocok untuk diringkas.")
                    } else {
                        val summary = brain.summarizeNotificationList(filtered, settingsProvider())
                        val latest = filtered.first()
                        if (latest.geminiSummary.isNullOrBlank()) {
                            val single = brain.summarizeNotification(latest, settingsProvider())
                            NotificationActionHub.updateSummary(latest.id, single.summary, single.urgency)
                        }
                        ToolExecutionResult.Success(summary)
                    }
                }
            }

            "notification_action" -> {
                if (trigger == TurnTrigger.NOTIFICATION_EVENT) {
                    return ToolExecutionResult.BlockedSecurity(
                        "Aksi notifikasi tidak dapat dipicu otomatis tanpa perintah langsung pengguna."
                    )
                }
                if (!permissions.isAccessibilityEnabled() && !permissions.isNotificationListenerEnabled()) {
                    ToolExecutionResult.Denied(
                        permissionName = "Accessibility Service",
                        guidance = "Aktifkan Accessibility Service di tab Karakter & Izin untuk membalas atau mengarsipkan notifikasi."
                    )
                } else {
                    val action = call.arguments["action"]
                        ?: call.arguments["type"]
                        ?: call.arguments.values.firstOrNull()
                        ?: ""
                    val replyText = call.arguments["reply_text"]
                        ?: call.arguments["message"]
                        ?: call.arguments["text"]
                    val target = call.arguments["target"]
                        ?: call.arguments["app_name"]
                        ?: call.arguments["id"]
                    if (action.isBlank()) {
                        ToolExecutionResult.Failure("Parameter 'action' wajib diisi (reply, archive, mark_read, delete, dismiss, open).")
                    } else {
                        val execContext = AndeeAccessibilityService.instance ?: context
                        NotificationActionHub.executeQuickAction(
                            context = execContext,
                            actionQuery = action,
                            replyText = replyText,
                            targetQuery = target
                        )
                    }
                }
            }

            "save_memory" -> {
                val title = call.arguments["title"].orEmpty().ifBlank { "Catatan A.S.U" }
                val content = call.arguments["content"].orEmpty()
                val category = call.arguments["category"].orEmpty().ifBlank { "Preferensi" }
                val pinned = call.arguments["pinned"]?.equals("true", ignoreCase = true) == true ||
                    call.arguments["pinned"] == "1"
                if (content.isBlank()) {
                    ToolExecutionResult.Failure("Isi catatan tidak boleh kosong.")
                } else {
                    repository.upsertLearnedMemory(
                        title = title,
                        content = content,
                        category = category,
                        isPinned = pinned
                    )
                    ToolExecutionResult.Success("Disimpan/diperbarui di Notebook lokal [$category]: $title")
                }
            }

            "search_memory" -> {
                val query = call.arguments["query"].orEmpty()
                val matches = repository.searchMemory(query)
                if (matches.isEmpty()) {
                    ToolExecutionResult.Success("Tidak ada catatan yang cocok untuk '$query' di Notebook.")
                } else {
                    val summary = matches.joinToString("\n") {
                        "- [${it.category}] ${it.title}: ${it.content}"
                    }
                    ToolExecutionResult.Success(summary)
                }
            }

            "save_skill" -> {
                val name = call.arguments["name"].orEmpty().trim()
                val triggerPhrase = call.arguments["trigger_phrase"]
                    ?: call.arguments["trigger"]
                    ?: name
                val stepsSummary = call.arguments["steps_summary"]
                    ?: call.arguments["steps"]
                    ?: ""
                val targetPkg = call.arguments["target_package"].orEmpty()
                if (name.isBlank() || stepsSummary.isBlank()) {
                    ToolExecutionResult.Failure("Parameter 'name' dan 'steps_summary' wajib diisi untuk save_skill.")
                } else if (AgentBrain.containsPotentialSecretLeak(stepsSummary)) {
                    ToolExecutionResult.BlockedSecurity("Dilarang menyimpan sandi, PIN, atau token di dalam Skill.")
                } else {
                    repository.upsertSkill(
                        name = name,
                        triggerPhrase = triggerPhrase,
                        targetPackage = targetPkg,
                        stepsSummary = stepsSummary,
                        isAutoLearned = false
                    )
                    ToolExecutionResult.Success("Skill '$name' disimpan dan siap dipakai ulang.")
                }
            }

            "run_skill" -> {
                val query = call.arguments["name"] ?: call.arguments["id"] ?: ""
                val skill = repository.findSkillByNameOrId(query)
                if (skill == null) {
                    ToolExecutionResult.Failure("Skill '$query' tidak ditemukan.")
                } else {
                    repository.recordSkillExecution(skill.id, succeeded = true)
                    var launchNote = ""
                    if (skill.targetPackage.isNotBlank()) {
                        val activePkg = AndeeAccessibilityService.lastActivePackage.value
                        if (!activePkg.equals(skill.targetPackage, ignoreCase = true)) {
                            val launchCtx = AndeeAccessibilityService.instance ?: context
                            val launchRes = AppLauncherHelper.launchApp(launchCtx, skill.targetPackage)
                            launchNote = if (launchRes.launched) {
                                kotlinx.coroutines.delay(650L)
                                "\nAplikasi target dibuka: ${launchRes.detail}"
                            } else {
                                "\nCatatan target app: ${launchRes.detail}"
                            }
                        }
                    }
                    ToolExecutionResult.Success(
                        "Blueprint Skill '${skill.name}' (pemicu: '${skill.triggerPhrase}', target: ${skill.targetPackage.ifBlank { "umum" }}):" +
                            "$launchNote\n" +
                            "Langkah: ${skill.stepsSummary}\n" +
                            "Urutan tool: ${skill.toolSequenceJson}\n" +
                            "Jalankan langkah-langkah ini secara bertahap dengan isDone=false hingga tuntas."
                    )
                }
            }

            "schedule_task" -> {
                val title = call.arguments["title"].orEmpty().ifBlank { "Tugas Terjadwal" }
                val instruction = call.arguments["instruction"].orEmpty()
                if (instruction.isBlank()) {
                    ToolExecutionResult.Failure("Instruksi tugas wajib diisi.")
                } else {
                    repository.addScheduledTask(title = title, instruction = instruction)
                    ToolExecutionResult.Success("Tugas '$title' ditambahkan ke jadwal Heartbeat.")
                }
            }

            "headset_mode" -> {
                val action = call.arguments["action"]
                    ?: call.arguments["mode"]
                    ?: call.arguments["state"]
                    ?: call.arguments.values.firstOrNull()
                    ?: "toggle"
                val activeSensingArg = call.arguments["active_sensing"]?.let { raw ->
                    when {
                        raw.equals("true", ignoreCase = true) || raw == "1" || raw.equals("on", ignoreCase = true) -> true
                        raw.equals("false", ignoreCase = true) || raw == "0" || raw.equals("off", ignoreCase = true) -> false
                        else -> null
                    }
                }
                val summary = onHeadsetModeCommand(action, activeSensingArg)
                ToolExecutionResult.Success(summary)
            }

            "get_time_and_location" -> {
                val queryPostal = call.arguments["postal_code"]
                    ?: call.arguments["kode_pos"]
                    ?: call.arguments["zip"]
                    ?: ""
                val country = call.arguments["country_code"]
                    ?: call.arguments["country"]
                    ?: settingsProvider().referenceCountryCode.ifBlank { "ID" }
                val s = settingsProvider()
                if (queryPostal.isNotBlank()) {
                    TimeLocationReferenceHelper.resolvePostalCodeLocation(queryPostal, country).fold(
                        onSuccess = { loc ->
                            val targetTime = TimeLocationReferenceHelper.readCurrentTimeReference(loc.inferredTimeZoneId)
                            ToolExecutionResult.Success(
                                "Waktu saat ini: ${targetTime.toSummaryLine()}\n" +
                                    "Lokasi Kode Pos ${loc.postalCode}: ${loc.displaySummary} [${loc.sourceLabel}]"
                            )
                        },
                        onFailure = { err ->
                            ToolExecutionResult.Failure(err.localizedMessage ?: "Gagal membaca lokasi kode pos.")
                        }
                    )
                } else {
                    val syncedResult = if (s.gpsAutoLocationEnabled &&
                        DeviceLocationSyncHelper.hasLocationPermission(context) &&
                        DeviceLocationSyncHelper.isGpsEnabled(context)
                    ) {
                        onSyncGpsLocation().getOrNull()
                    } else {
                        null
                    }
                    val latestSettings = settingsProvider()
                    val refBlock = TimeLocationReferenceHelper.buildSystemReferenceBlock(latestSettings)
                    val gpsNote = when {
                        syncedResult != null ->
                            "\nGPS sinkron langsung: ${syncedResult.displaySummary} [${syncedResult.sourceLabel}]."
                        !DeviceLocationSyncHelper.hasLocationPermission(context) ->
                            "\nCatatan GPS: Izin lokasi belum diaktifkan."
                        !DeviceLocationSyncHelper.isGpsEnabled(context) ->
                            "\nCatatan GPS: GPS perangkat sedang mati. Nyalakan GPS untuk memperbarui lokasi saat ini."
                        else -> ""
                    }
                    ToolExecutionResult.Success("$refBlock$gpsNote")
                }
            }

            "set_location_postal_code" -> {
                if (trigger == TurnTrigger.NOTIFICATION_EVENT || trigger == TurnTrigger.HEARTBEAT_TASK) {
                    return ToolExecutionResult.BlockedSecurity(
                        "Perubahan lokasi referensi diblokir pada giliran ${trigger.name}."
                    )
                }
                val postal = (call.arguments["postal_code"]
                    ?: call.arguments["kode_pos"]
                    ?: call.arguments["zip"]
                    ?: call.arguments.values.firstOrNull()
                    ?: "").trim()
                val country = (call.arguments["country_code"]
                    ?: call.arguments["country"]
                    ?: settingsProvider().referenceCountryCode.ifBlank { "ID" }).trim()
                if (postal.isBlank()) {
                    ToolExecutionResult.Failure("Parameter 'postal_code' wajib diisi.")
                } else {
                    onSetPostalLocation(postal, country).fold(
                        onSuccess = { loc ->
                            val tzSnapshot = TimeLocationReferenceHelper.readCurrentTimeReference(loc.inferredTimeZoneId)
                            ToolExecutionResult.Success(
                                "Referensi lokasi kode pos ${loc.postalCode} (${loc.displaySummary}) disimpan permanen ke Referensi Sistem & Notebook (tanpa GPS). Waktu referensi: ${tzSnapshot.toSummaryLine()}."
                            )
                        },
                        onFailure = { err ->
                            ToolExecutionResult.Failure(err.localizedMessage ?: "Gagal menyimpan kode pos '$postal'.")
                        }
                    )
                }
            }

            "speak" -> {
                val message = call.arguments["message"].orEmpty()
                if (message.isNotBlank()) {
                    onSpeakRequested(message)
                    ToolExecutionResult.Success("Mengucapkan pesan suara.")
                } else {
                    ToolExecutionResult.Failure("Pesan suara kosong.")
                }
            }

            else -> ToolExecutionResult.Failure("Tool '${call.toolName}' tidak dikenali.")
        }
    }

    private suspend inline fun ensureAccessibility(
        block: suspend (AndeeAccessibilityService) -> ToolExecutionResult
    ): ToolExecutionResult {
        val service = AndeeAccessibilityService.instance
        if (service == null || !permissions.isAccessibilityEnabled()) {
            return ToolExecutionResult.Denied(
                permissionName = "Accessibility Service",
                guidance = "Buka tab Karakter & Izin -> ikuti panduan 'Izinkan setelan terbatas' -> aktifkan A.S.U di Aksesibilitas."
            )
        }
        return block(service)
    }

    private fun parsePointPair(raw: String?): Pair<Float, Float>? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().removePrefix("(").removeSuffix(")")
        val parts = cleaned.split(",", ";", " ").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val x = parts[0].toFloatOrNull() ?: return null
        val y = parts[1].toFloatOrNull() ?: return null
        return x to y
    }
}
