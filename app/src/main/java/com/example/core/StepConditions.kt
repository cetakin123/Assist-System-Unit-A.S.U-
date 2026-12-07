package com.example.core

/**
 * Syarat tunggu per aksi — konsep `do_steps` dari Mika (github.com/wangzan101/mika, Apache-2.0),
 * ditulis ulang untuk A.S.U.
 *
 * AI boleh mengirim beberapa toolCalls dalam satu langkah. Setiap aksi boleh membawa syarat:
 *  - `expect`      : teks yang harus MUNCUL di layar (boleh beberapa alternatif dipisah `|`)
 *  - `expect_gone` : teks yang harus HILANG dari layar (mis. "Memuat", "Loading")
 *  - `expect_app`  : aplikasi yang harus tampil (nama package atau potongannya, mis. "whatsapp")
 *  - `wait_stable` : "true" → tunggu layar diam dulu
 *  - `timeout_s`   : batas tunggu (default 8, maks 20 detik)
 *
 * Syarat dicek oleh KODE (polling Accessibility), bukan dengan bertanya ke AI "sudah selesai loading?".
 * Bila tidak terpenuhi dalam batas waktu, sisa aksi di langkah itu dihentikan dan AI diberi tahu.
 */
data class StepCondition(
    val expect: List<String> = emptyList(),
    val expectGone: List<String> = emptyList(),
    val expectApp: String? = null,
    val waitStable: Boolean = false,
    val timeoutMs: Long = StepConditions.DEFAULT_TIMEOUT_MS
) {
    val hasCheck: Boolean get() = expect.isNotEmpty() || expectGone.isNotEmpty() || expectApp != null

    fun describe(): String = buildList {
        if (expect.isNotEmpty()) add("expect=\"${expect.joinToString("|")}\"")
        if (expectGone.isNotEmpty()) add("expect_gone=\"${expectGone.joinToString("|")}\"")
        if (expectApp != null) add("expect_app=\"$expectApp\"")
        if (waitStable) add("wait_stable")
    }.joinToString(", ")
}

data class StepOutcome(
    val met: Boolean,
    val waitedMs: Long,
    val detail: String
)

/** Cara membaca layar yang dibutuhkan pengecek syarat (diimplementasikan di AndeeAccessibilityService). */
interface ScreenProbe {
    /** True bila teks (tanpa beda huruf besar/kecil) terlihat di text/desc/hint elemen mana pun. */
    fun containsText(query: String): Boolean
    fun activePackage(): String
    suspend fun awaitStable(maxWaitMs: Long)
    suspend fun pause(ms: Long)
}

object StepConditions {
    const val DEFAULT_TIMEOUT_MS = 8_000L
    const val MAX_TIMEOUT_MS = 20_000L
    private const val POLL_MS = 200L

    val CONDITION_KEYS = setOf("expect", "expect_gone", "expect_app", "wait_stable", "timeout_s")

    /** null bila aksi tidak membawa syarat apa pun. */
    fun parse(args: Map<String, String>): StepCondition? {
        if (CONDITION_KEYS.none { !args[it].isNullOrBlank() }) return null
        fun alternatives(key: String): List<String> =
            args[key].orEmpty().split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val waitStable = args["wait_stable"]?.trim()?.lowercase() in setOf("true", "1", "ya", "yes")
        val timeoutMs = args["timeout_s"]?.trim()?.replace(',', '.')?.toDoubleOrNull()
            ?.let { (it * 1000).toLong() }
            ?.coerceIn(500L, MAX_TIMEOUT_MS)
            ?: DEFAULT_TIMEOUT_MS
        val cond = StepCondition(
            expect = alternatives("expect"),
            expectGone = alternatives("expect_gone"),
            expectApp = args["expect_app"]?.trim()?.takeIf { it.isNotEmpty() },
            waitStable = waitStable,
            timeoutMs = timeoutMs
        )
        return cond.takeIf { it.hasCheck || it.waitStable }
    }

    /** Buang argumen syarat sebelum aksi dijalankan / dibandingkan (redundansi, skill). */
    fun strip(call: AgentToolCall): AgentToolCall {
        if (call.arguments.keys.none { it in CONDITION_KEYS }) return call
        return call.copy(arguments = call.arguments.filterKeys { it !in CONDITION_KEYS })
    }

    /** "whatsapp" cocok dengan "com.whatsapp"; "com.whatsapp" cocok persis. */
    fun packageMatches(active: String, expected: String): Boolean {
        val a = active.trim().lowercase()
        val e = expected.trim().lowercase()
        if (a.isEmpty() || e.isEmpty()) return false
        return a == e || a.contains(e) || a.split('.').any { it == e }
    }

    /** Daftar syarat yang BELUM terpenuhi pada kondisi layar saat ini (kosong = terpenuhi). */
    fun unmet(cond: StepCondition, probe: ScreenProbe): List<String> = buildList {
        if (cond.expect.isNotEmpty() && cond.expect.none { probe.containsText(it) }) {
            add("teks \"${cond.expect.joinToString("\" / \"")}\" belum muncul")
        }
        cond.expectGone.filter { probe.containsText(it) }.forEach { add("teks \"$it\" masih ada") }
        if (cond.expectApp != null && !packageMatches(probe.activePackage(), cond.expectApp)) {
            add("aplikasi aktif ${probe.activePackage().ifBlank { "?" }}, bukan ${cond.expectApp}")
        }
    }

    suspend fun await(
        cond: StepCondition,
        probe: ScreenProbe,
        clock: () -> Long = { System.currentTimeMillis() }
    ): StepOutcome {
        val start = clock()
        if (cond.waitStable) probe.awaitStable(cond.timeoutMs)
        if (!cond.hasCheck) {
            return StepOutcome(met = true, waitedMs = clock() - start, detail = "layar sudah diam")
        }
        var missing = unmet(cond, probe)
        while (missing.isNotEmpty() && clock() - start < cond.timeoutMs) {
            probe.pause(POLL_MS)
            missing = unmet(cond, probe)
        }
        val waited = clock() - start
        return if (missing.isEmpty()) {
            StepOutcome(true, waited, "syarat terpenuhi (${cond.describe()})")
        } else {
            StepOutcome(false, waited, missing.joinToString("; "))
        }
    }
}
