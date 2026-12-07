package com.example.core

data class ScannedScreenContext(
    val activePackage: String,
    val isBrowserApp: Boolean,
    val detectedUrl: String?,
    val screenSnapshot: String
)

data class ScreenScanSummaryResult(
    val headline: String,
    val summary: String,
    val spokenScript: String,
    val detectedUrl: String? = null,
    val isBrowserArticle: Boolean = false,
    val mood: OrbMood = OrbMood.HAPPY
)

object ScreenScanAnalyzer {

    private val browserPackages = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "com.sec.android.app.sbrowser",
        "com.sec.android.app.sbrowser.beta",
        "org.mozilla.firefox",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "org.mozilla.klar",
        "com.microsoft.emmx",
        "com.brave.browser",
        "com.opera.browser",
        "com.opera.mini.native",
        "com.opera.gx",
        "com.vivaldi.browser",
        "com.duckduckgo.mobile.android",
        "com.kiwibrowser.browser",
        "com.mi.globalbrowser",
        "com.android.browser",
        "com.UCMobile.intl",
        "mark.via.gp",
        "com.ecosia.android",
        "com.naver.whale",
        "com.yandex.browser"
    )

    private val urlBarIds = setOf(
        "url_bar",
        "url_field",
        "location_bar",
        "location_bar_status",
        "address_bar",
        "omnibox_text",
        "mozac_browser_toolbar_url_view",
        "search_box_text",
        "browser_url",
        "url"
    )

    private val blockedSchemes = listOf(
        "chrome://",
        "chrome-native://",
        "about:",
        "javascript:",
        "data:",
        "file://",
        "content://",
        "edge://",
        "brave://",
        "opera://"
    )

    private val placeholderPhrases = listOf(
        "telusuri atau ketik",
        "search or type",
        "cari atau ketik",
        "masukkan alamat",
        "enter web address",
        "ketik url"
    )

    private val domainRegex = Regex(
        """^(https?://)?([a-zA-Z0-9-]+\.)+[a-zA-Z]{2,}(:\d+)?(/[^\s]*)?$"""
    )

    private val inlineHttpRegex = Regex(
        """https?://[^\s"'<>\]\)]+""",
        RegexOption.IGNORE_CASE
    )

    fun isBrowserPackage(packageName: String): Boolean {
        val clean = packageName.trim().lowercase()
        if (clean.isEmpty()) return false
        if (clean in browserPackages) return true
        return clean.contains("browser") || clean.contains("chrome") || clean.contains("sbrowser")
    }

    fun normalizeCandidateUrl(raw: String): String? {
        var cleaned = raw.trim()
            .trim('"', '\'', '`', '(', ')', '[', ']', '<', '>', ',', ';')
        if (cleaned.isBlank() || cleaned.length < 4) return null
        val lower = cleaned.lowercase()
        if (blockedSchemes.any { lower.startsWith(it) }) return null
        if (placeholderPhrases.any { lower.contains(it) }) return null
        if (cleaned.contains(' ') || cleaned.contains('\n')) return null

        // Trim trailing sentence punctuation unless part of URL path/query
        while (cleaned.endsWith(".") || cleaned.endsWith("!") || cleaned.endsWith("?")) {
            cleaned = cleaned.dropLast(1)
        }

        if (!domainRegex.matches(cleaned)) return null

        return if (cleaned.startsWith("http://", ignoreCase = true) ||
            cleaned.startsWith("https://", ignoreCase = true)
        ) {
            cleaned
        } else {
            "https://$cleaned"
        }
    }

    fun extractUrlFromScreenSnapshot(snapshot: String, isBrowser: Boolean): String? {
        if (snapshot.isBlank()) return null
        val lines = snapshot.lines()

        // Priority 1: Nodes whose resource ID matches a known browser URL bar
        for (line in lines) {
            val idMatch = Regex("""\bid=([A-Za-z0-9_.-]+)""").find(line)?.groupValues?.getOrNull(1)?.lowercase()
            if (idMatch != null && (idMatch in urlBarIds || idMatch.contains("url_bar") || idMatch.contains("address_bar"))) {
                extractQuotedAttributes(line).forEach { candidate ->
                    normalizeCandidateUrl(candidate)?.let { return it }
                }
            }
        }

        // Priority 2: Explicit http(s) URLs anywhere in visible screen attributes
        for (line in lines) {
            val match = inlineHttpRegex.find(line)
            if (match != null) {
                normalizeCandidateUrl(match.value)?.let { return it }
            }
        }

        // Priority 3: If inside a browser, accept a clean domain/path candidate from early toolbar nodes
        if (isBrowser) {
            for (line in lines.take(35)) {
                extractQuotedAttributes(line).forEach { candidate ->
                    val normalized = normalizeCandidateUrl(candidate)
                    if (normalized != null && (candidate.contains('/') || candidate.count { it == '.' } >= 1)) {
                        return normalized
                    }
                }
            }
        }
        return null
    }

    private fun extractQuotedAttributes(line: String): List<String> {
        return Regex("""(?:text|desc|hint)="([^"]+)"""")
            .findAll(line)
            .map { it.groupValues[1] }
            .toList()
    }
}
