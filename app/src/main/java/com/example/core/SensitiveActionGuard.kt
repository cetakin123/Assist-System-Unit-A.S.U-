package com.example.core

data class SensitiveActionAssessment(
    val requiresConfirmation: Boolean,
    val category: String = "",
    val title: String = "",
    val message: String = "",
    val confirmLabel: String = "Ya, Lanjutkan",
    val blocksRemoteApproval: Boolean = false
)

/**
 * Deterministic safety guardrail inspired by Mika's Ask Mode vs Autonomous Mode:
 * intercepts financial, destructive, or security-sensitive UI actions before execution.
 */
object SensitiveActionGuard {

    private val financialKeywords = listOf(
        "bayar", "bayar sekarang", "lanjut bayar", "checkout", "beli sekarang",
        "buat pesanan", "place order", "confirm order", "konfirmasi pembayaran",
        "transfer", "kirim uang", "top up", "topup", "pay now", "purchase",
        "subscribe", "langganan", "qris", "tagihan", "pembayaran"
    )

    private val destructiveKeywords = listOf(
        "hapus akun", "delete account", "hapus permanen", "copot pemasangan",
        "uninstall", "factory reset", "reset pabrik", "format", "hapus semua",
        "revoke access", "cabut akses", "nonaktifkan akun"
    )

    private val authOrOtpKeywords = listOf(
        "kode otp", "verifikasi otp", "two-factor", "2fa", "masukkan pin",
        "konfirmasi pin", "authorize", "otorisasi"
    )

    private val elementRefRegex = Regex("""^(?:#\s*(\d{1,4})|\[(\d{1,4})\])$""")

    private fun collectReferencedElementLines(call: AgentToolCall, screenSnapshot: String): List<String> {
        if (screenSnapshot.isBlank()) return emptyList()
        val numbers = mutableSetOf<Int>()
        listOf("query", "target", "from_query", "to_query").forEach { key ->
            val v = call.arguments[key]?.trim().orEmpty()
            elementRefRegex.matchEntire(v)?.let { m ->
                m.groupValues[1].ifEmpty { m.groupValues[2] }.toIntOrNull()?.let { numbers.add(it) }
            }
        }
        listOf("index", "element", "element_index", "target_index", "from_index", "to_index").forEach { key ->
            call.arguments[key]?.trim()?.removePrefix("#")?.removeSurrounding("[", "]")?.toIntOrNull()
                ?.let { numbers.add(it) }
        }
        if (numbers.isEmpty()) return emptyList()
        return screenSnapshot.lineSequence()
            .map { it.trimStart() }
            .filter { line -> numbers.any { n -> line.startsWith("- [$n] ") } }
            .map { line ->
                // Hanya ambil atribut teks agar kata seperti "id=format_toolbar" tidak memicu
                // false positive kata kunci destruktif ("format").
                Regex("""(?:text|desc|hint)="([^"]*)"""").findAll(line).joinToString(" ") { it.groupValues[1] }
            }
            .toList()
    }

    fun inspectToolCall(
        call: AgentToolCall,
        screenSnapshot: String,
        safetyMode: ExecutionSafetyMode,
        trigger: TurnTrigger
    ): SensitiveActionAssessment {
        val enforceAskMode = safetyMode == ExecutionSafetyMode.ASK_MODE

        if (!enforceAskMode) {
            return SensitiveActionAssessment(requiresConfirmation = false)
        }

        val tool = call.toolName.trim().lowercase()
        val targetArg = (call.arguments["query"]
            ?: call.arguments["target"]
            ?: call.arguments["from_query"]
            ?: call.arguments["action"]
            ?: "").trim()
        val textArg = call.arguments["text"].orEmpty().trim()

        // 1. Sensitive system actions
        if (tool == "global_action") {
            val act = call.arguments["action"]?.trim()?.lowercase().orEmpty()
            if (act == "power_dialog" || act == "lock_screen") {
                return SensitiveActionAssessment(
                    requiresConfirmation = true,
                    category = "SYSTEM_POWER",
                    title = "Konfirmasi Aksi Sistem (Ask Mode)",
                    message = "A.S.U akan menjalankan aksi sistem '$act'. Lanjutkan?",
                    confirmLabel = "Ya, Jalankan",
                    blocksRemoteApproval = true
                )
            }
        }

        if (tool == "system_control") {
            val act = call.arguments["action"]?.trim()?.lowercase().orEmpty()
            if (act == "airplane" || act == "security") {
                return SensitiveActionAssessment(
                    requiresConfirmation = true,
                    category = "SYSTEM_SENSITIVE",
                    title = "Konfirmasi Pengaturan Sensitif (Ask Mode)",
                    message = "A.S.U akan membuka/mengubah kontrol '$act'. Izinkan?",
                    confirmLabel = "Ya, Buka",
                    blocksRemoteApproval = false
                )
            }
        }

        // 2. Tap / Scroll-and-tap / Long-press / Type-submit inspection
        val isUiInteraction = tool in setOf(
            "tap_node", "scroll_and_tap", "long_press", "tap_first_result", "tap_xy"
        ) || (tool == "type_text" && call.arguments["submit"]?.equals("true", ignoreCase = true) == true)

        if (!isUiInteraction) {
            return SensitiveActionAssessment(requiresConfirmation = false)
        }

        // Nomor elemen ("#12" / index="12") tidak mengandung kata kunci, jadi ambil baris
        // elemen tersebut dari snapshot agar tombol "Bayar"/"Hapus akun" tetap tertangkap.
        val referencedLines = collectReferencedElementLines(call, screenSnapshot)

        val haystack = buildString {
            append(targetArg.lowercase())
            append(' ')
            append(textArg.lowercase())
            referencedLines.forEach { line ->
                append(' ')
                append(line.lowercase())
            }
        }.trim()

        // For tap_xy, check if the screen around that area or active screen has clear payment/destructive buttons
        val matchedFinancial = financialKeywords.firstOrNull { kw ->
            haystack.contains(kw) ||
                (tool == "tap_xy" && screenSnapshot.lowercase().contains(kw))
        }
        if (matchedFinancial != null) {
            return SensitiveActionAssessment(
                requiresConfirmation = true,
                category = "FINANCIAL",
                title = "Konfirmasi Transaksi / Pembayaran (Ask Mode)",
                message = "Terdeteksi aksi finansial ('$matchedFinancial'). A.S.U berhenti sejenak demi keamananmu. Periksa layar lalu ketuk Ya untuk melanjutkan atau Batalkan.",
                confirmLabel = "Ya, Lanjutkan Aksi",
                blocksRemoteApproval = true
            )
        }

        val matchedDestructive = destructiveKeywords.firstOrNull { kw ->
            haystack.contains(kw)
        }
        if (matchedDestructive != null) {
            return SensitiveActionAssessment(
                requiresConfirmation = true,
                category = "DESTRUCTIVE",
                title = "Konfirmasi Aksi Hapus / Reset (Ask Mode)",
                message = "Terdeteksi aksi berisiko ('$matchedDestructive'). Lanjutkan tindakan ini?",
                confirmLabel = "Ya, Lanjutkan",
                blocksRemoteApproval = true
            )
        }

        val matchedAuth = authOrOtpKeywords.firstOrNull { kw ->
            haystack.contains(kw)
        }
        if (matchedAuth != null) {
            return SensitiveActionAssessment(
                requiresConfirmation = true,
                category = "AUTH_OTP",
                title = "Konfirmasi Verifikasi / Keamanan (Ask Mode)",
                message = "Layar memerlukan langkah verifikasi/PIN ('$matchedAuth'). Izinkan A.S.U atau ambil alih secara manual.",
                confirmLabel = "Ya, Lanjutkan",
                blocksRemoteApproval = true
            )
        }

        return SensitiveActionAssessment(requiresConfirmation = false)
    }
}

/**
 * Perception strategy helper mirroring Mika's Accessibility-first + Vision fallback design.
 */
object ScreenPerceptionHelper {
    private val sparseUiHints = listOf(
        "WebView", "FlutterView", "SurfaceView", "TextureView", "GLSurfaceView", "ReactRootView"
    )

    fun countInteractiveLines(screenSnapshot: String): Int {
        if (screenSnapshot.isBlank()) return 0
        return screenSnapshot.lineSequence().count { line ->
            val trimmed = line.trimStart()
            trimmed.startsWith("- [")
        }
    }

    fun shouldUseVisionFallback(
        screenSnapshot: String,
        step: Int,
        lastStepFailed: Boolean,
        visionEnabled: Boolean
    ): Boolean {
        if (!visionEnabled) return false
        if (lastStepFailed) return true
        val nodeLines = countInteractiveLines(screenSnapshot)
        if (nodeLines < 5 && step >= 1) return true
        if (nodeLines < 10 && sparseUiHints.any { screenSnapshot.contains(it, ignoreCase = true) }) {
            return true
        }
        return false
    }
}
