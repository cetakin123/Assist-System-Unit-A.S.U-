package com.example.device

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Provides live web search, webpage text extraction, and browser launching for Andee.
 */
data class FetchedWebArticle(
    val url: String,
    val title: String,
    val bodyText: String,
    val isSuccess: Boolean,
    val errorMessage: String? = null
)

object WebBrowserTool {

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    suspend fun searchWeb(query: String): String = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext "Kata kunci pencarian web kosong."
        }
        val encoded = URLEncoder.encode(cleanQuery, "UTF-8")

        val results = mutableListOf<SearchHit>()

        // 1. DuckDuckGo HTML endpoint
        runCatching {
            val req = Request.Builder()
                .url("https://html.duckduckgo.com/html/?q=$encoded")
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val html = resp.body?.string().orEmpty()
                    results.addAll(parseDuckDuckGoHtml(html))
                }
            }
        }

        // 2. Fallback: DuckDuckGo Instant Answer API
        if (results.isEmpty()) {
            runCatching {
                val req = Request.Builder()
                    .url("https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1")
                    .header("User-Agent", USER_AGENT)
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val json = JSONObject(resp.body?.string().orEmpty())
                        val abs = json.optString("AbstractText").trim()
                        val absUrl = json.optString("AbstractURL").trim()
                        val heading = json.optString("Heading").trim().ifBlank { cleanQuery }
                        if (abs.isNotBlank()) {
                            results.add(SearchHit(heading, absUrl, abs))
                        }
                        val related = json.optJSONArray("RelatedTopics")
                        if (related != null) {
                            for (i in 0 until minOf(related.length(), 4)) {
                                val item = related.optJSONObject(i) ?: continue
                                val text = item.optString("Text").trim()
                                val url = item.optString("FirstURL").trim()
                                if (text.isNotBlank() && url.isNotBlank()) {
                                    results.add(SearchHit(text.take(70), url, text))
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Fallback: Wikipedia Search (Indonesian then English)
        if (results.isEmpty()) {
            for (lang in listOf("id", "en")) {
                if (results.isNotEmpty()) break
                runCatching {
                    val req = Request.Builder()
                        .url("https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=4&utf8=&format=json")
                        .header("User-Agent", "AndeeAndroidAgent/1.0")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val json = JSONObject(resp.body?.string().orEmpty())
                            val arr = json.optJSONObject("query")?.optJSONArray("search")
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val obj = arr.optJSONObject(i) ?: continue
                                    val title = obj.optString("title").trim()
                                    val snippet = stripHtml(obj.optString("snippet"))
                                    if (title.isNotBlank()) {
                                        val wikiUrl = "https://$lang.wikipedia.org/wiki/" +
                                            URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
                                        results.add(SearchHit(title, wikiUrl, snippet))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (results.isEmpty()) {
            return@withContext "Tidak ditemukan hasil web untuk '$cleanQuery'. Pastikan perangkat terhubung ke internet."
        }

        val timeSnap = TimeLocationReferenceHelper.readCurrentTimeReference()
        buildString {
            appendLine(TimeLocationReferenceHelper.buildFreshnessMetadataBanner(timeSnap))
            appendLine("Hasil pencarian web untuk \"$cleanQuery\":")
            results.take(6).forEachIndexed { idx, hit ->
                appendLine("${idx + 1}. ${hit.title}")
                if (hit.url.isNotBlank()) appendLine("   URL: ${hit.url}")
                if (hit.snippet.isNotBlank()) appendLine("   Ringkasan: ${hit.snippet}")
            }
            appendLine("Catatan: Prioritaskan informasi dari tahun ${timeSnap.year} dan periksa tanggal terbit sebelum menjawab.")
        }.trim()
    }

    suspend fun fetchArticleForSummary(rawUrl: String): FetchedWebArticle = withContext(Dispatchers.IO) {
        val normalized = normalizeWebUrl(rawUrl)
        val parsed = normalized.toHttpUrlOrNull()
            ?: return@withContext FetchedWebArticle(
                url = rawUrl,
                title = "",
                bodyText = "",
                isSuccess = false,
                errorMessage = "URL halaman web tidak valid: $rawUrl"
            )

        runCatching {
            val req = Request.Builder()
                .url(parsed)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext FetchedWebArticle(
                        url = normalized,
                        title = "",
                        bodyText = "",
                        isSuccess = false,
                        errorMessage = "Gagal membuka halaman (HTTP ${resp.code})."
                    )
                }
                val html = resp.body?.string().orEmpty().take(420_000)
                extractArticleFromHtml(normalized, html)
            }
        }.getOrElse { err ->
            FetchedWebArticle(
                url = normalized,
                title = "",
                bodyText = "",
                isSuccess = false,
                errorMessage = err.localizedMessage ?: "Kesalahan jaringan saat membaca tautan."
            )
        }
    }

    fun extractArticleFromHtml(normalizedUrl: String, html: String): FetchedWebArticle {
        val rawTitle = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.let(::stripHtml)
            ?.takeIf { it.isNotBlank() }
            ?: Regex("""<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)?.let(::stripHtml)
            .orEmpty()

        val articleBlock = Regex("<article[^>]*>([\\s\\S]*?)</article>", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)
            ?.let(::stripHtml)
            .orEmpty()

        val mainBlock = if (articleBlock.length < 350) {
            Regex("<main[^>]*>([\\s\\S]*?)</main>", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
                ?.let(::stripHtml)
                .orEmpty()
        } else ""

        val cleanedFull = html
            .replace(Regex("<header[\\s\\S]*?</header>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<nav[\\s\\S]*?</nav>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<footer[\\s\\S]*?</footer>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<aside[\\s\\S]*?</aside>", RegexOption.IGNORE_CASE), " ")
            .let(::stripHtml)

        val chosenBody = when {
            articleBlock.length >= 350 -> articleBlock
            mainBlock.length >= 350 -> mainBlock
            cleanedFull.isNotBlank() -> cleanedFull
            else -> stripHtml(html)
        }.take(12_000)

        return if (chosenBody.isBlank()) {
            FetchedWebArticle(
                url = normalizedUrl,
                title = rawTitle,
                bodyText = "",
                isSuccess = false,
                errorMessage = "Halaman tidak memuat teks artikel yang dapat diekstrak."
            )
        } else {
            FetchedWebArticle(
                url = normalizedUrl,
                title = rawTitle,
                bodyText = chosenBody,
                isSuccess = true
            )
        }
    }

    fun extractPublishedDateFromHtml(html: String): String? {
        val patterns = listOf(
            Regex("""<meta[^>]*property=["']article:published_time["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]*content=["']([^"']+)["'][^>]*property=["']article:published_time["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]*property=["']og:updated_time["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]*name=["'](?:pubdate|publish-date|date|dc\.date\.issued|article\.published)["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex(""""datePublished"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE),
            Regex(""""dateModified"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE),
            Regex("""<time[^>]*datetime=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        )
        for (regex in patterns) {
            val raw = regex.find(html)?.groupValues?.getOrNull(1)?.trim()
            if (!raw.isNullOrBlank()) {
                return raw.take(32)
            }
        }
        return null
    }

    suspend fun fetchWebPage(rawUrl: String): String = withContext(Dispatchers.IO) {
        val normalized = normalizeWebUrl(rawUrl)
        val parsed = normalized.toHttpUrlOrNull()
            ?: return@withContext "URL halaman web tidak valid: $rawUrl"

        runCatching {
            val req = Request.Builder()
                .url(parsed)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext "Gagal membuka halaman (HTTP ${resp.code}): $normalized"
                }
                val html = resp.body?.string().orEmpty().take(320_000)
                val article = extractArticleFromHtml(normalized, html)
                val publishedDate = extractPublishedDateFromHtml(html)
                val text = (if (article.isSuccess) article.bodyText else stripHtml(html)).take(4500)
                val title = article.title
                val timeSnap = TimeLocationReferenceHelper.readCurrentTimeReference()
                if (text.isBlank()) {
                    "Halaman berhasil dimuat ($normalized) tetapi tidak memuat teks yang dapat diekstrak."
                } else {
                    buildString {
                        appendLine(TimeLocationReferenceHelper.buildFreshnessMetadataBanner(timeSnap))
                        if (title.isNotBlank()) appendLine("Judul: $title")
                        if (!publishedDate.isNullOrBlank()) appendLine("Tanggal Terbit/Diperbarui: $publishedDate")
                        appendLine("URL: $normalized")
                        appendLine()
                        append(text)
                    }.trim()
                }
            }
        }.getOrElse { err ->
            "Gagal membaca halaman $normalized: ${err.localizedMessage ?: "kesalahan jaringan"}"
        }
    }

    fun openUrlInBrowser(context: Context, rawUrl: String): Boolean {
        val normalized = normalizeWebUrl(rawUrl)
        if (normalized.toHttpUrlOrNull() == null) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return AppLauncherHelper.tryStartActivity(context, intent)
    }

    fun searchInBrowser(context: Context, queryOrUrl: String): Boolean {
        val clean = queryOrUrl.trim()
        if (clean.isEmpty()) return false
        val looksLikeUrl = clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("https://", ignoreCase = true) ||
            (!clean.contains(" ") && clean.contains(".") && clean.length >= 4)
        if (looksLikeUrl) {
            return openUrlInBrowser(context, clean)
        }
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val googleSearchIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=$encoded")
        ).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (AppLauncherHelper.tryStartActivity(context, googleSearchIntent)) {
            return true
        }
        val webSearchIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra("query", clean)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return AppLauncherHelper.tryStartActivity(context, webSearchIntent)
    }

    fun normalizeWebUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    private fun parseDuckDuckGoHtml(html: String): List<SearchHit> {
        val linkRegex = Regex(
            """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        val snippetRegex = Regex(
            """<a[^>]*class="[^"]*result__snippet[^"]*"[^>]*>([\s\S]*?)</a>|<div[^>]*class="[^"]*result__snippet[^"]*"[^>]*>([\s\S]*?)</div>""",
            RegexOption.IGNORE_CASE
        )

        val links = linkRegex.findAll(html).toList()
        val snippets = snippetRegex.findAll(html).toList()

        return links.take(5).mapIndexedNotNull { index, match ->
            val rawHref = match.groupValues[1]
            val title = stripHtml(match.groupValues[2])
            if (title.isBlank()) return@mapIndexedNotNull null
            val url = decodeDuckDuckGoHref(rawHref)
            val snippetMatch = snippets.getOrNull(index)
            val snippetRaw = snippetMatch?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: snippetMatch?.groupValues?.getOrNull(2).orEmpty()
            SearchHit(title = title, url = url, snippet = stripHtml(snippetRaw))
        }
    }

    private fun decodeDuckDuckGoHref(rawHref: String): String {
        val unescaped = rawHref.replace("&amp;", "&")
        val uddg = Regex("[?&]uddg=([^&]+)").find(unescaped)?.groupValues?.getOrNull(1)
        if (!uddg.isNullOrBlank()) {
            return runCatching { URLDecoder.decode(uddg, "UTF-8") }.getOrDefault(unescaped)
        }
        return if (unescaped.startsWith("//")) "https:$unescaped" else unescaped
    }

    private fun stripHtml(raw: String): String {
        return raw
            .replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<noscript[\\s\\S]*?</noscript>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<svg[\\s\\S]*?</svg>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private data class SearchHit(
        val title: String,
        val url: String,
        val snippet: String
    )
}
