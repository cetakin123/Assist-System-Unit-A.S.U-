package com.example.core

/**
 * Represents a clickable skip/close/dismiss button belonging to an ad or promotional overlay.
 */
data class AdControlCandidate(
    val label: String,
    val x: Float?,
    val y: Float?,
    val priority: Int,
    val rawLine: String
)

/**
 * Structured result from inspecting a screen accessibility tree snapshot for ads,
 * sponsored cards, skip/close controls, and unskippable ad countdowns.
 */
data class ScreenAdReport(
    val hasAnyAdSignals: Boolean,
    val hasFullScreenOrBlockingAd: Boolean,
    val isCountdownLocked: Boolean,
    val skipOrCloseCandidates: List<AdControlCandidate>,
    val sponsoredLineCount: Int,
    val adNetworkHints: List<String>,
    val promptSummary: String
)

data class ExecutedStepRecord(
    val step: Int,
    val toolName: String,
    val signature: String,
    val screenFingerprint: String,
    val succeeded: Boolean
)

data class RedundantCallDecision(
    val shouldBlock: Boolean,
    val reason: String = ""
)

/**
 * Pure-Kotlin ad detector & bypass strategist operating on Accessibility snapshots and node labels.
 */
object ScreenAdDetector {

    private val sponsoredExactLabels = setOf(
        "ad", "ads", "iklan", "bersponsor", "sponsored", "promoted", "promo", "advertisement", "adchoices"
    )

    private val sponsoredSubstrings = listOf(
        "sponsored", "bersponsor", "dipromosikan", "promoted", "advertisement",
        "iklan ·", "· iklan", "ad ·", "· ad", "adchoices", "google ads", "penawaran bersponsor",
        "paid promotion", "promosi berbayar", "reward in", "video iklan akan"
    )

    private val sponsoredViewIds = listOf(
        "ad_badge", "ad_attribution", "sponsored_label", "native_ad", "ad_container",
        "ad_overlay", "ad_banner", "promo_badge", "sponsored_badge", "ad_info_button",
        "ad_cta", "ad_advertiser", "ad_call_to_action"
    )

    private val adNetworkHintsKeywords = listOf(
        "applovin", "unityads", "unity ads", "vungle", "pangle", "admob",
        "google_ads", "ironsource", "mbridge", "inmobi", "doubleclick", "adcolony"
    )

    private val explicitAdSkipTexts = listOf(
        "skip ad", "skip ads", "skip video", "lewati iklan", "lewati", "tutup iklan",
        "close ad", "dismiss ad", "skip", "no thanks", "tidak, terima kasih",
        "tidak terima kasih", "lain kali", "nanti saja", "ababaikan iklan", "abaikan"
    )

    private val explicitAdSkipIds = listOf(
        "skip_ad", "ad_skip", "skip_button", "btn_skip", "interstitial_close",
        "ad_close", "close_ad", "dismiss_ad", "rewarded_close", "ia_close_button"
    )

    private val genericCloseTexts = setOf(
        "close", "tutup", "x", "×", "✕", "dismiss", "cancel", "batal"
    )

    private val genericCloseIds = listOf(
        "close_button", "btn_close", "close_btn", "dismiss_button", "iv_close"
    )

    private val countdownRegex = Regex(
        "(?:skip(?:\\s+ads?)?|lewati(?:\\s+iklan)?|reward|hadiah|selesai|ends?)\\s*(?:in|dalam)?\\s*\\d+\\s*(?:s|detik|dtk|sec)?|\\b0:\\d{2}\\b",
        RegexOption.IGNORE_CASE
    )

    private val posRegex = Regex("pos=\\((\\d+),(\\d+)\\)")
    private val textAttrRegex = Regex("""text="([^"]*)"""")
    private val descAttrRegex = Regex("""desc="([^"]*)"""")
    private val idAttrRegex = Regex("""id=([^\s\]]+)""")

    fun containsSponsoredIndicator(combinedText: String, viewId: String = ""): Boolean {
        val textNorm = combinedText.lowercase().trim()
        val idNorm = viewId.lowercase().trim()

        if (idNorm.isNotBlank() && sponsoredViewIds.any { idNorm.contains(it) }) {
            return true
        }
        if (adNetworkHintsKeywords.any { textNorm.contains(it) || idNorm.contains(it) }) {
            return true
        }
        if (textNorm.isBlank()) return false

        val tokens = textNorm.split(Regex("[\\s·•|,/:()\\[\\]]+")).filter { it.isNotEmpty() }
        if (tokens.any { it in sponsoredExactLabels }) {
            return true
        }
        if (sponsoredSubstrings.any { textNorm.contains(it) }) {
            return true
        }
        return false
    }

    /**
     * Returns priority > 0 when a UI node is likely a Skip Ad / Close Ad button, 0 otherwise.
     */
    fun isSkipOrCloseAdControl(
        text: String,
        desc: String,
        viewId: String,
        adContextActive: Boolean
    ): Int {
        val t = text.trim().lowercase()
        val d = desc.trim().lowercase()
        val id = viewId.trim().lowercase()
        val combined = "$t $d".trim()

        // Never treat a countdown like "Skip in 5" / "Lewati dalam 4" as clickable skip yet
        if (countdownRegex.containsMatchIn(combined) &&
            !combined.equals("skip", ignoreCase = true) &&
            !combined.equals("lewati", ignoreCase = true) &&
            !combined.equals("skip ad", ignoreCase = true) &&
            !combined.equals("lewati iklan", ignoreCase = true)
        ) {
            return 0
        }

        if (id.isNotBlank() && explicitAdSkipIds.any { id.contains(it) }) {
            return 100
        }
        if (explicitAdSkipTexts.any { kw ->
                t == kw || d == kw || combined.contains(kw)
            }
        ) {
            // Exact "skip ad" / "lewati iklan" gets top priority
            return if (combined.contains("iklan") || combined.contains("ad")) 95 else 80
        }

        if (adContextActive) {
            if (id.isNotBlank() && genericCloseIds.any { id.contains(it) }) {
                return 70
            }
            if (t in genericCloseTexts || d in genericCloseTexts) {
                return 65
            }
        }
        return 0
    }

    fun extractCoordinates(line: String): Pair<Float, Float>? {
        val m = posRegex.find(line) ?: return null
        val x = m.groupValues.getOrNull(1)?.toFloatOrNull() ?: return null
        val y = m.groupValues.getOrNull(2)?.toFloatOrNull() ?: return null
        return x to y
    }

    fun analyzeSnapshot(snapshot: String): ScreenAdReport {
        if (snapshot.isBlank()) {
            return ScreenAdReport(
                hasAnyAdSignals = false,
                hasFullScreenOrBlockingAd = false,
                isCountdownLocked = false,
                skipOrCloseCandidates = emptyList(),
                sponsoredLineCount = 0,
                adNetworkHints = emptyList(),
                promptSummary = ""
            )
        }

        val lines = snapshot.lines()
        val lowerAll = snapshot.lowercase()

        var sponsoredCount = 0
        val networkHints = linkedSetOf<String>()
        var hasCountdownText = false
        var interactiveCount = 0

        for (line in lines) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("- [")) {
                interactiveCount++
            }
            val textVal = textAttrRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
            val descVal = descAttrRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
            val idVal = idAttrRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
            val combined = "$textVal $descVal".trim()

            if (containsSponsoredIndicator(combined, idVal)) {
                sponsoredCount++
            }
            adNetworkHintsKeywords.forEach { hint ->
                if (combined.lowercase().contains(hint) || idVal.lowercase().contains(hint)) {
                    networkHints.add(hint)
                }
            }
            if (countdownRegex.containsMatchIn(combined)) {
                hasCountdownText = true
            }
        }

        val adOverlayIdPresent = lowerAll.contains("interstitial") ||
            lowerAll.contains("ad_overlay") ||
            lowerAll.contains("ad_container") ||
            lowerAll.contains("rewarded") ||
            networkHints.isNotEmpty()

        val adContextActive = sponsoredCount > 0 || adOverlayIdPresent || hasCountdownText

        val skipCandidates = mutableListOf<AdControlCandidate>()
        for (line in lines) {
            if (!line.trimStart().startsWith("- [")) continue
            val textVal = textAttrRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
            val descVal = descAttrRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
            val idVal = idAttrRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
            val priority = isSkipOrCloseAdControl(textVal, descVal, idVal, adContextActive)
            if (priority > 0) {
                val coords = extractCoordinates(line)
                val label = textVal.ifBlank { descVal.ifBlank { idVal.ifBlank { "Tutup Iklan" } } }
                skipCandidates.add(
                    AdControlCandidate(
                        label = label,
                        x = coords?.first,
                        y = coords?.second,
                        priority = priority,
                        rawLine = line.trim()
                    )
                )
            }
        }
        val sortedSkips = skipCandidates.sortedByDescending { it.priority }

        val isCountdownLocked = hasCountdownText && sortedSkips.isEmpty()
        val hasBlockingOverlay = adOverlayIdPresent ||
            isCountdownLocked ||
            (sponsoredCount >= 1 && interactiveCount <= 8) ||
            (sponsoredCount >= 1 && sortedSkips.isNotEmpty() && interactiveCount <= 12)

        val hasAny = sponsoredCount > 0 || sortedSkips.isNotEmpty() || adOverlayIdPresent || isCountdownLocked

        val summary = if (!hasAny) {
            ""
        } else {
            buildString {
                appendLine("[DETEKSI IKLAN DI LAYAR]")
                if (sortedSkips.isNotEmpty()) {
                    val top = sortedSkips.first()
                    val coordStr = if (top.x != null && top.y != null) {
                        " di pos=(${top.x.toInt()},${top.y.toInt()})"
                    } else ""
                    appendLine("- Tombol lewati/tutup iklan terdeteksi: '${top.label}'$coordStr. Prioritaskan mengetuk tombol ini (`tap_node` atau `tap_xy`) jika iklan menutupi tugas.")
                }
                if (isCountdownLocked) {
                    appendLine("- Terdeteksi iklan dengan hitung mundur (belum bisa dilewati). Tunggu sebentar (`wait_and_read`), coba `global_action(back)`, atau cari jalur lain; jika tetap macet panggil `ask_user_confirmation`.")
                }
                if (sponsoredCount > 0) {
                    appendLine("- Terdeteksi $sponsoredCount elemen bersponsor/iklan ([IKLAN]). ABAIKAN kartu bertanda iklan/sponsored; pilih hasil organik di bawahnya atau scroll ke bawah.")
                }
                if (hasBlockingOverlay && sortedSkips.isEmpty() && !isCountdownLocked) {
                    appendLine("- Overlay iklan/pop-up menghalangi layar. Coba `global_action(back)` / tutup pop-up / jalur alternatif, atau panggil `ask_user_confirmation` bila tidak bisa dilewati.")
                }
            }.trim()
        }

        return ScreenAdReport(
            hasAnyAdSignals = hasAny,
            hasFullScreenOrBlockingAd = hasBlockingOverlay,
            isCountdownLocked = isCountdownLocked,
            skipOrCloseCandidates = sortedSkips,
            sponsoredLineCount = sponsoredCount,
            adNetworkHints = networkHints.toList(),
            promptSummary = summary
        )
    }
}

/**
 * Pure-Kotlin screen awareness & anti-repetition utilities for AgentOrchestrator.
 */
object ScreenAwarenessTracker {

    private val pkgRegex = Regex("""Package aktif:\s*([^\s|]+)""")

    private val terminalHighLevelTools = setOf(
        "play_youtube",
        "playstore_install",
        "browser_search",
        "open_url",
        "open_app",
        "system_control",
        "notification_action",
        "headset_mode"
    )

    private val readOnlyTools = setOf(
        "read_screen",
        "wait_and_read",
        "read_notifications",
        "search_memory"
    )

    private val multiStepGoalHints = listOf(
        " lalu ", " kemudian ", " habis itu ", " setelah itu ", " dan ketik", " dan kirim",
        " dan balas", " dan tulis", " dan klik", " dan pilih", " dan cari", " and ", " then ",
        " login", " masuk akun", " install ", " pasang "
    )

    fun extractActivePackage(snapshot: String): String {
        val m = pkgRegex.find(snapshot) ?: return ""
        return m.groupValues.getOrNull(1)?.trim().orEmpty()
    }

    fun computeScreenFingerprint(snapshot: String): String {
        if (snapshot.isBlank()) return "empty"
        val pkg = extractActivePackage(snapshot)
        val normalizedLines = snapshot.lineSequence()
            .filter { line ->
                val t = line.trimStart()
                t.startsWith("- [")
            }
            .take(35)
            .map { line ->
                // Strip noisy volatile numbers such as clocks/countdown seconds
                line.trim()
                    .replace(Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b"""), "<time>")
            }
            .joinToString("\n")
        return "$pkg|${normalizedLines.hashCode()}"
    }

    fun normalizeCallSignature(call: AgentToolCall): String {
        val sortedArgs = call.arguments.entries
            .filter { it.value.isNotBlank() }
            .sortedBy { it.key.lowercase() }
            .joinToString("&") { "${it.key.lowercase()}=${it.value.trim().lowercase()}" }
        return "${call.toolName.trim().lowercase()}($sortedArgs)"
    }

    fun isTerminalHighLevelTool(toolName: String): Boolean =
        toolName.trim().lowercase() in terminalHighLevelTools

    fun isReadOnlyObservationTool(toolName: String): Boolean =
        toolName.trim().lowercase() in readOnlyTools

    fun isSingleActionUserGoal(userGoal: String): Boolean {
        val lower = " ${userGoal.lowercase().trim()} "
        return multiStepGoalHints.none { lower.contains(it) }
    }

    fun shouldBlockRedundantCall(
        call: AgentToolCall,
        currentFingerprint: String,
        recentRecords: List<ExecutedStepRecord>
    ): RedundantCallDecision {
        val tool = call.toolName.trim().lowercase()
        if (tool == "ask_user_confirmation" || tool == "speak") {
            return RedundantCallDecision(shouldBlock = false)
        }

        val sig = normalizeCallSignature(call)
        val last = recentRecords.lastOrNull()

        // 1. Block exact identical mutating call repeated consecutively or on the exact same screen
        if (!isReadOnlyObservationTool(tool)) {
            val sameSigOnSameScreen = recentRecords.any {
                it.succeeded && it.signature == sig && it.screenFingerprint == currentFingerprint
            }
            if (sameSigOnSameScreen) {
                return RedundantCallDecision(
                    shouldBlock = true,
                    reason = "Aksi '${call.toolName}' dengan parameter yang sama sudah berhasil pada layar ini. Jika tujuan tercapai akhiri dengan isDone=true, atau pilih cara lain."
                )
            }

            // 2. Block repeating terminal high-level launch/play/install/search/system actions twice
            if (isTerminalHighLevelTool(tool) && recentRecords.any { it.succeeded && it.signature == sig }) {
                return RedundantCallDecision(
                    shouldBlock = true,
                    reason = "Perintah '${call.toolName}' sudah berhasil dieksekusi sebelumnya. Jangan ulangi lagi; verifikasi hasil layar atau akhiri dengan isDone=true."
                )
            }

            // 3. Cap same coordinate tap_xy on identical unchanged screen
            if (tool == "tap_xy" && last != null && last.succeeded && last.signature == sig && last.screenFingerprint == currentFingerprint) {
                return RedundantCallDecision(
                    shouldBlock = true,
                    reason = "Ketukan koordinat yang sama tidak mengubah layar. Coba elemen lain, scroll, atau minta bantuan pengguna."
                )
            }
        } else {
            // Read-only loops: allow up to 2 consecutive read/wait on identical screen, block 3rd
            val trailingReadsSameScreen = recentRecords
                .takeLast(2)
                .count { it.succeeded && isReadOnlyObservationTool(it.toolName) && it.screenFingerprint == currentFingerprint }
            if (trailingReadsSameScreen >= 2 && last != null && last.signature == sig) {
                return RedundantCallDecision(
                    shouldBlock = true,
                    reason = "Layar sudah dibaca beberapa kali tanpa perubahan baru. Ambil aksi lain atau akhiri tugas."
                )
            }
        }

        return RedundantCallDecision(shouldBlock = false)
    }

    /**
     * Evaluates whether a mutating goal appears already satisfied on the current screen so the loop
     * can stop cleanly instead of doing extra verification loops.
     */
    fun detectCompletedGoalReply(
        userGoal: String,
        executedSuccessCalls: List<AgentToolCall>,
        lastSuccessfulOutput: String,
        currentPackage: String,
        adReport: ScreenAdReport
    ): String? {
        if (executedSuccessCalls.isEmpty() || adReport.hasFullScreenOrBlockingAd) return null

        val lastCall = executedSuccessCalls.last()
        val tool = lastCall.toolName.trim().lowercase()

        // Terminal high-level action just succeeded on a single-action prompt
        if (isSingleActionUserGoal(userGoal)) {
            when (tool) {
                "play_youtube" -> {
                    if (currentPackage.contains("youtube", ignoreCase = true) ||
                        lastSuccessfulOutput.contains("Memutar", ignoreCase = true) ||
                        lastSuccessfulOutput.contains("Membuka pencarian", ignoreCase = true)
                    ) {
                        return lastSuccessfulOutput
                    }
                }
                "playstore_install" -> {
                    if (lastSuccessfulOutput.contains("menekan tombol", ignoreCase = true) ||
                        lastSuccessfulOutput.contains("sudah terpasang", ignoreCase = true)
                    ) {
                        return lastSuccessfulOutput
                    }
                }
                "browser_search", "open_url", "system_control", "notification_action" -> {
                    return lastSuccessfulOutput
                }
                "open_app" -> {
                    val requested = (lastCall.arguments["app_name"]
                        ?: lastCall.arguments["app"]
                        ?: lastCall.arguments["name"]
                        ?: "").lowercase().trim()
                    if (requested.isNotBlank() &&
                        currentPackage.isNotBlank() &&
                        !currentPackage.contains("com.andee.agent") &&
                        (currentPackage.lowercase().contains(requested.replace(" ", "")) ||
                            lastSuccessfulOutput.contains("Berhasil membuka", ignoreCase = true))
                    ) {
                        return lastSuccessfulOutput
                    }
                }
            }
        }
        return null
    }
}
