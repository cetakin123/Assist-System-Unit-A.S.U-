package com.example.device

import com.example.data.AndeeSettings
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class TimeReferenceSnapshot(
    val epochMillis: Long,
    val isoDate: String,
    val formattedDate: String,
    val formattedTime: String,
    val formattedTimeWithSeconds: String,
    val dayOfWeekName: String,
    val partOfDay: String,
    val timeZoneId: String,
    val zoneShortLabel: String,
    val isWeekend: Boolean
) {
    val year: Int
        get() = isoDate.take(4).toIntOrNull()
            ?: Calendar.getInstance().get(Calendar.YEAR)

    fun toSummaryLine(): String =
        "$formattedDate, pukul $formattedTime $zoneShortLabel ($partOfDay) | Zona: $timeZoneId"
}

data class PostalLocationResult(
    val postalCode: String,
    val countryCode: String,
    val areaOrDistrict: String,
    val cityOrRegency: String,
    val provinceOrState: String,
    val countryName: String,
    val displaySummary: String,
    val inferredTimeZoneId: String,
    val approximateLat: Double? = null,
    val approximateLon: Double? = null,
    val sourceLabel: String,
    val isApproximateOffline: Boolean = false
)

object TimeLocationReferenceHelper {

    private val idLocale = Locale("id", "ID")

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val explicitPostalRegex = Regex(
        """(?i)(?:kode\s*pos|kodepos|postal\s*code|zip\s*code|pos)\s*(?:saya|aku|ku|rumah|kantor|lokasi|di|adalah|:|=)?\s*([A-Za-z0-9][A-Za-z0-9\-\s]{2,9})"""
    )

    private val fiveDigitIndoRegex = Regex("""\b([1-9][0-9]{4})\b""")

    fun normalizePostalCode(raw: String): String =
        raw.trim().uppercase(Locale.US).replace(Regex("\\s+"), " ")

    fun isValidPostalCode(raw: String): Boolean {
        val clean = normalizePostalCode(raw)
        if (clean.length !in 3..10) return false
        return clean.any { it.isDigit() } && clean.all { it.isLetterOrDigit() || it == '-' || it == ' ' }
    }

    /**
     * Extracts a postal code from natural user input.
     * Avoids matching random numbers/OTPs/prices unless the user explicitly mentions postal code
     * OR is directly answering an assistant question about postal code.
     */
    fun extractPostalCodeFromText(
        userText: String,
        lastAssistantMessage: String? = null
    ): String? {
        val clean = userText.trim()
        if (clean.isEmpty()) return null

        explicitPostalRegex.find(clean)?.let { match ->
            val candidate = match.groupValues[1].trim()
            val indoMatch = fiveDigitIndoRegex.find(candidate)?.groupValues?.get(1)
            val chosen = indoMatch ?: candidate
            if (isValidPostalCode(chosen)) {
                return normalizePostalCode(chosen)
            }
        }

        val lastLower = lastAssistantMessage?.lowercase().orEmpty()
        val assistantAskedPostal = lastLower.contains("kode pos") ||
            lastLower.contains("kodepos") ||
            lastLower.contains("postal code") ||
            lastLower.contains("zip code")
        if (assistantAskedPostal) {
            fiveDigitIndoRegex.find(clean)?.groupValues?.get(1)?.let { return it }
            val stripped = clean.trim().trimEnd('.', '!', '?')
            if (isValidPostalCode(stripped) && stripped.length <= 10) {
                return normalizePostalCode(stripped)
            }
        }

        return null
    }

    fun readCurrentTimeReference(
        preferredTimeZoneId: String = "",
        nowMillis: Long = System.currentTimeMillis()
    ): TimeReferenceSnapshot {
        val tz = resolveTimeZone(preferredTimeZoneId)
        val cal = Calendar.getInstance(tz).apply { timeInMillis = nowMillis }
        val dateObj = Date(nowMillis)

        val isoFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }
        val dateFmt = SimpleDateFormat("EEEE, d MMMM yyyy", idLocale).apply { timeZone = tz }
        val timeFmt = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = tz }
        val timeSecFmt = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = tz }

        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
        val dayName = indonesianDayName(dayOfWeek)
        val partOfDay = when (hour) {
            in 0..4 -> "Dini Hari"
            in 5..10 -> "Pagi"
            in 11..14 -> "Siang"
            in 15..17 -> "Sore"
            else -> "Malam"
        }

        val formattedDateRaw = dateFmt.format(dateObj)
        // Ensure Indonesian day prefix even on JVM locales with fallback English formatting
        val monthFmt = SimpleDateFormat("d MMMM yyyy", idLocale).apply { timeZone = tz }
        val formattedDate = if (formattedDateRaw.startsWith(dayName, ignoreCase = true)) {
            formattedDateRaw.replaceFirstChar { it.uppercaseChar() }
        } else {
            "$dayName, ${monthFmt.format(dateObj)}"
        }

        return TimeReferenceSnapshot(
            epochMillis = nowMillis,
            isoDate = isoFmt.format(dateObj),
            formattedDate = formattedDate,
            formattedTime = timeFmt.format(dateObj),
            formattedTimeWithSeconds = timeSecFmt.format(dateObj),
            dayOfWeekName = dayName,
            partOfDay = partOfDay,
            timeZoneId = tz.id,
            zoneShortLabel = formatZoneShortLabel(tz, nowMillis),
            isWeekend = dayOfWeek == Calendar.SATURDAY || dayOfWeek == Calendar.SUNDAY
        )
    }

    fun resolveTimeZone(preferredTimeZoneId: String): TimeZone {
        val clean = preferredTimeZoneId.trim()
        if (clean.isNotEmpty()) {
            val candidate = TimeZone.getTimeZone(clean)
            if (candidate.id.equals(clean, ignoreCase = true) ||
                (!clean.equals("GMT", ignoreCase = true) && candidate.id != "GMT")
            ) {
                return candidate
            }
        }
        return TimeZone.getDefault()
    }

    fun formatZoneShortLabel(tz: TimeZone, nowMillis: Long): String {
        return when (tz.id) {
            "Asia/Jakarta", "Asia/Pontianak" -> "WIB"
            "Asia/Makassar", "Asia/Ujung_Pandang" -> "WITA"
            "Asia/Jayapura" -> "WIT"
            else -> {
                val offsetMinutes = tz.getOffset(nowMillis) / 60_000
                val sign = if (offsetMinutes >= 0) "+" else "-"
                val absMin = kotlin.math.abs(offsetMinutes)
                val hrs = absMin / 60
                val mins = absMin % 60
                if (mins == 0) "UTC$sign${"%02d".format(Locale.US, hrs)}:00"
                else "UTC$sign${"%02d".format(Locale.US, hrs)}:${"%02d".format(Locale.US, mins)}"
            }
        }
    }

    private fun indonesianDayName(dayOfWeek: Int): String = when (dayOfWeek) {
        Calendar.SUNDAY -> "Minggu"
        Calendar.MONDAY -> "Senin"
        Calendar.TUESDAY -> "Selasa"
        Calendar.WEDNESDAY -> "Rabu"
        Calendar.THURSDAY -> "Kamis"
        Calendar.FRIDAY -> "Jumat"
        Calendar.SATURDAY -> "Sabtu"
        else -> "Hari"
    }

    private val explicitFourDigitYearRegex = Regex("""\b(19|20)\d{2}\b""")

    private val timeSensitiveKeywords = listOf(
        "terbaru", "terkini", "terupdate", "update terbaru", "sekarang", "saat ini",
        "hari ini", "minggu ini", "bulan ini", "tahun ini", "baru rilis", "sedang tayang",
        "jadwal tayang", "box office", "trending", "viral", "berita hari",
        "latest", "today", "this week", "this month", "this year", "recent", "newest",
        "upcoming", "now playing", "current", "new release"
    )

    fun isTimeSensitiveQuery(query: String): Boolean {
        val lower = query.trim().lowercase(Locale.US)
        if (lower.isEmpty()) return false
        return timeSensitiveKeywords.any { lower.contains(it) }
    }

    /**
     * Appends the current year to time-sensitive search queries (e.g. "film terbaru" -> "film terbaru 2026")
     * so browsers and search engines return fresh results instead of stale previous-year pages.
     * Leaves URLs, explicit-year queries, and timeless queries untouched.
     */
    fun enrichQueryWithCurrentYearIfTimeSensitive(query: String, currentYear: Int): String {
        val clean = query.trim()
        if (clean.isEmpty()) return clean
        val looksLikeUrl = clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("https://", ignoreCase = true) ||
            (!clean.contains(" ") && clean.contains(".") && clean.length >= 4)
        if (looksLikeUrl) return clean
        if (explicitFourDigitYearRegex.containsMatchIn(clean)) return clean
        return if (isTimeSensitiveQuery(clean)) "$clean $currentYear" else clean
    }

    fun buildFreshnessMetadataBanner(timeSnap: TimeReferenceSnapshot): String =
        "[ACUAN WAKTU REAL-TIME] ${timeSnap.formattedDate}, pukul ${timeSnap.formattedTime} ${timeSnap.zoneShortLabel} (Tanggal ISO: ${timeSnap.isoDate} | Tahun berjalan: ${timeSnap.year})"

    fun buildSystemReferenceBlock(
        settings: AndeeSettings,
        nowMillis: Long = System.currentTimeMillis(),
        includeDetailedCoordinates: Boolean = true
    ): String {
        val deviceTime = readCurrentTimeReference("", nowMillis)
        val refTz = settings.referenceTimeZoneId.trim()
        val hasSeparateRefTz = refTz.isNotEmpty() && !refTz.equals(deviceTime.timeZoneId, ignoreCase = true)

        return buildString {
            appendLine("- Waktu Perangkat Saat Ini: ${deviceTime.toSummaryLine()} (${if (deviceTime.isWeekend) "Akhir Pekan" else "Hari Kerja"})")
            appendLine("- Tanggal ISO & Tahun Berjalan: ${deviceTime.isoDate} (Tahun ${deviceTime.year})")
            if (hasSeparateRefTz) {
                val refTime = readCurrentTimeReference(refTz, nowMillis)
                appendLine("- Waktu Wilayah Referensi: ${refTime.toSummaryLine()}")
            }
            val summary = settings.referenceLocationSummary.trim()
            val postal = settings.referencePostalCode.trim()
            if (summary.isNotEmpty() || postal.isNotEmpty()) {
                val resolvedSummary = summary.ifBlank { "Kode Pos $postal" }
                val source = settings.referenceLocationSource.trim().ifBlank { "GPS Otomatis" }
                val coordText = if (includeDetailedCoordinates &&
                    settings.referenceLatitude != null &&
                    settings.referenceLongitude != null
                ) {
                    " (${"%.4f".format(Locale.US, settings.referenceLatitude)}, ${"%.4f".format(Locale.US, settings.referenceLongitude)})"
                } else {
                    ""
                }
                append("- Lokasi Pengguna Saat Ini: $resolvedSummary [Sumber: $source]$coordText")
            } else {
                append("- Lokasi Pengguna Saat Ini: Belum terdeteksi. Minta pengguna menyalakan GPS atau memberi izin lokasi agar A.S.U dapat menyesuaikan konteks lokasi saat ini.")
            }
        }.trimEnd()
    }

    suspend fun resolvePostalCodeLocation(
        rawPostalCode: String,
        rawCountryCode: String = "ID"
    ): Result<PostalLocationResult> = withContext(Dispatchers.IO) {
        val postal = normalizePostalCode(rawPostalCode)
        if (!isValidPostalCode(postal)) {
            return@withContext Result.failure(
                IllegalArgumentException("Kode pos '$rawPostalCode' tidak valid. Masukkan 3–10 karakter angka/huruf.")
            )
        }
        val country = rawCountryCode.trim().uppercase(Locale.US).ifBlank { "ID" }

        // 1. Online Nominatim OpenStreetMap (no API key, no GPS)
        val nominatimResult = runCatching { queryNominatimPostal(postal, country) }.getOrNull()
        if (nominatimResult != null) {
            return@withContext Result.success(nominatimResult)
        }

        // 2. Online Zippopotam fallback (supports many countries cleanly)
        val zippoResult = runCatching { queryZippopotam(postal, country) }.getOrNull()
        if (zippoResult != null) {
            return@withContext Result.success(zippoResult)
        }

        // 3. Offline Indonesian 5-digit prefix intelligence fallback
        if (country == "ID") {
            resolveOfflineIndonesianPostalPrefix(postal)?.let {
                return@withContext Result.success(it)
            }
        }

        // 4. Generic offline postal fallback so saving never breaks offline
        Result.success(
            PostalLocationResult(
                postalCode = postal,
                countryCode = country,
                areaOrDistrict = "",
                cityOrRegency = "",
                provinceOrState = "",
                countryName = if (country == "ID") "Indonesia" else country,
                displaySummary = "Wilayah Kode Pos $postal ($country)",
                inferredTimeZoneId = TimeZone.getDefault().id,
                approximateLat = null,
                approximateLon = null,
                sourceLabel = "Kode Pos Manual (Offline)",
                isApproximateOffline = true
            )
        )
    }

    private fun queryNominatimPostal(postal: String, countryCode: String): PostalLocationResult? {
        val encodedPostal = URLEncoder.encode(postal, "UTF-8")
        val encodedCountry = URLEncoder.encode(countryCode.lowercase(Locale.US), "UTF-8")
        val url =
            "https://nominatim.openstreetmap.org/search?postalcode=$encodedPostal&countrycodes=$encodedCountry&format=jsonv2&addressdetails=1&limit=1"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "ASU-Android-Assistant/1.6 (non-gps postal resolver)")
            .header("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty().trim()
            if (!body.startsWith("[")) return null
            val arr = JSONArray(body)
            if (arr.length() == 0) return null
            val item = arr.optJSONObject(0) ?: return null
            val address = item.optJSONObject("address") ?: JSONObject()

            val area = listOf(
                address.optString("suburb"),
                address.optString("village"),
                address.optString("neighbourhood"),
                address.optString("city_district"),
                address.optString("town")
            ).firstOrNull { it.isNotBlank() }.orEmpty()

            val city = listOf(
                address.optString("city"),
                address.optString("county"),
                address.optString("municipality"),
                address.optString("town"),
                address.optString("regency")
            ).firstOrNull { it.isNotBlank() }.orEmpty()

            val province = listOf(
                address.optString("state"),
                address.optString("province"),
                address.optString("region")
            ).firstOrNull { it.isNotBlank() }.orEmpty()

            val countryName = address.optString("country").ifBlank {
                if (countryCode == "ID") "Indonesia" else countryCode
            }
            val lat = item.optString("lat").toDoubleOrNull()
            val lon = item.optString("lon").toDoubleOrNull()
            val displayNameParts = listOf(area, city, province, countryName)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            val summary = if (displayNameParts.isNotEmpty()) {
                displayNameParts.joinToString(", ")
            } else {
                item.optString("display_name").ifBlank { "Kode Pos $postal ($countryName)" }
            }

            val tzId = inferTimeZoneFromLocation(
                countryCode = countryCode,
                postalCode = postal,
                provinceOrState = province,
                longitude = lon
            )

            return PostalLocationResult(
                postalCode = postal,
                countryCode = countryCode,
                areaOrDistrict = area,
                cityOrRegency = city,
                provinceOrState = province,
                countryName = countryName,
                displaySummary = summary,
                inferredTimeZoneId = tzId,
                approximateLat = lat,
                approximateLon = lon,
                sourceLabel = "Kode Pos Online (OSM)",
                isApproximateOffline = false
            )
        }
    }

    private fun queryZippopotam(postal: String, countryCode: String): PostalLocationResult? {
        val encodedCountry = URLEncoder.encode(countryCode.lowercase(Locale.US), "UTF-8")
        val encodedPostal = URLEncoder.encode(postal, "UTF-8")
        val req = Request.Builder()
            .url("https://api.zippopotam.us/$encodedCountry/$encodedPostal")
            .header("User-Agent", "ASU-Android-Assistant/1.6")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val raw = resp.body?.string().orEmpty()
            val root = JSONObject(raw)
            val places = root.optJSONArray("places") ?: return null
            if (places.length() == 0) return null
            val first = places.optJSONObject(0) ?: return null
            val placeName = first.optString("place name").trim()
            val state = first.optString("state").trim()
            val countryName = root.optString("country").trim().ifBlank { countryCode }
            val lat = first.optString("latitude").toDoubleOrNull()
            val lon = first.optString("longitude").toDoubleOrNull()
            val parts = listOf(placeName, state, countryName).filter { it.isNotBlank() }.distinct()
            val summary = parts.joinToString(", ").ifBlank { "Kode Pos $postal ($countryName)" }
            val tzId = inferTimeZoneFromLocation(countryCode, postal, state, lon)

            return PostalLocationResult(
                postalCode = postal,
                countryCode = countryCode,
                areaOrDistrict = placeName,
                cityOrRegency = placeName,
                provinceOrState = state,
                countryName = countryName,
                displaySummary = summary,
                inferredTimeZoneId = tzId,
                approximateLat = lat,
                approximateLon = lon,
                sourceLabel = "Kode Pos Online (Zippopotam)",
                isApproximateOffline = false
            )
        }
    }

    fun resolveOfflineIndonesianPostalPrefix(rawPostal: String): PostalLocationResult? {
        val clean = normalizePostalCode(rawPostal)
        if (!clean.matches(Regex("^[1-9][0-9]{4}$"))) return null
        val prefix2 = clean.substring(0, 2).toIntOrNull() ?: return null

        data class PrefixRegion(
            val cityHint: String,
            val province: String,
            val tzId: String,
            val approxLat: Double,
            val approxLon: Double
        )

        val region = when (prefix2) {
            10 -> PrefixRegion("Jakarta Pusat", "DKI Jakarta", "Asia/Jakarta", -6.1805, 106.8284)
            11 -> PrefixRegion("Jakarta Barat", "DKI Jakarta", "Asia/Jakarta", -6.1674, 106.7637)
            12 -> PrefixRegion("Jakarta Selatan", "DKI Jakarta", "Asia/Jakarta", -6.2615, 106.8106)
            13 -> PrefixRegion("Jakarta Timur", "DKI Jakarta", "Asia/Jakarta", -6.2250, 106.9004)
            14 -> PrefixRegion("Jakarta Utara", "DKI Jakarta", "Asia/Jakarta", -6.1214, 106.7741)
            15 -> PrefixRegion("Tangerang / Tangerang Selatan", "Banten", "Asia/Jakarta", -6.1783, 106.6319)
            16 -> PrefixRegion("Bogor / Depok", "Jawa Barat", "Asia/Jakarta", -6.5971, 106.8060)
            17 -> PrefixRegion("Bekasi", "Jawa Barat", "Asia/Jakarta", -6.2383, 106.9756)
            in 20..22 -> PrefixRegion("Medan & Sekitarnya", "Sumatera Utara", "Asia/Jakarta", 3.5952, 98.6722)
            in 23..24 -> PrefixRegion("Banda Aceh & Sekitarnya", "Aceh", "Asia/Jakarta", 5.5483, 95.3238)
            in 25..27 -> PrefixRegion("Padang & Sekitarnya", "Sumatera Barat", "Asia/Jakarta", -0.9471, 100.4172)
            in 28..29 -> PrefixRegion("Pekanbaru / Batam", "Riau / Kepulauan Riau", "Asia/Jakarta", 0.5071, 101.4478)
            in 30..33 -> PrefixRegion("Palembang / Bangka Belitung", "Sumatera Selatan / Babel", "Asia/Jakarta", -2.9761, 104.7754)
            in 34..35 -> PrefixRegion("Bandar Lampung & Sekitarnya", "Lampung", "Asia/Jakarta", -5.4292, 105.2610)
            in 36..37 -> PrefixRegion("Jambi & Sekitarnya", "Jambi", "Asia/Jakarta", -1.6101, 103.6131)
            in 38..39 -> PrefixRegion("Bengkulu & Sekitarnya", "Bengkulu", "Asia/Jakarta", -3.7928, 102.2608)
            40 -> PrefixRegion("Bandung / Cimahi", "Jawa Barat", "Asia/Jakarta", -6.9175, 107.6191)
            41 -> PrefixRegion("Purwakarta / Karawang / Subang", "Jawa Barat", "Asia/Jakarta", -6.3227, 107.3376)
            42 -> PrefixRegion("Serang / Cilegon / Pandeglang", "Banten", "Asia/Jakarta", -6.1104, 106.1640)
            in 43..44 -> PrefixRegion("Sukabumi / Cianjur / Garut", "Jawa Barat", "Asia/Jakarta", -6.9277, 106.9300)
            45 -> PrefixRegion("Cirebon / Indramayu / Majalengka", "Jawa Barat", "Asia/Jakarta", -6.7320, 108.5523)
            46 -> PrefixRegion("Tasikmalaya / Ciamis / Banjar", "Jawa Barat", "Asia/Jakarta", -7.3274, 108.2207)
            in 50..51 -> PrefixRegion("Semarang / Pekalongan / Kendal", "Jawa Tengah", "Asia/Jakarta", -6.9667, 110.4167)
            in 52..54 -> PrefixRegion("Tegal / Purwokerto / Kebumen", "Jawa Tengah", "Asia/Jakarta", -7.4314, 109.2478)
            55 -> PrefixRegion("Yogyakarta / Sleman / Bantul", "DI Yogyakarta", "Asia/Jakarta", -7.7956, 110.3695)
            56 -> PrefixRegion("Magelang / Temanggung / Wonosobo", "Jawa Tengah", "Asia/Jakarta", -7.4797, 110.2177)
            in 57..59 -> PrefixRegion("Surakarta (Solo) / Kudus / Pati", "Jawa Tengah", "Asia/Jakarta", -7.5755, 110.8243)
            60 -> PrefixRegion("Surabaya", "Jawa Timur", "Asia/Jakarta", -7.2575, 112.7521)
            in 61..63 -> PrefixRegion("Sidoarjo / Gresik / Mojokerto / Madiun", "Jawa Timur", "Asia/Jakarta", -7.4478, 112.7183)
            64 -> PrefixRegion("Kediri / Blitar / Tulungagung", "Jawa Timur", "Asia/Jakarta", -7.8480, 112.0178)
            65 -> PrefixRegion("Malang / Batu", "Jawa Timur", "Asia/Jakarta", -7.9666, 112.6326)
            in 66..69 -> PrefixRegion("Jember / Banyuwangi / Madura", "Jawa Timur", "Asia/Jakarta", -8.1845, 113.6681)
            in 70..72 -> PrefixRegion("Banjarmasin / Banjarbaru", "Kalimantan Selatan", "Asia/Makassar", -3.3186, 114.5944)
            in 73..74 -> PrefixRegion("Palangka Raya & Sekitarnya", "Kalimantan Tengah", "Asia/Jakarta", -2.2136, 113.9108)
            in 75..77 -> PrefixRegion("Samarinda / Balikpapan / Tarakan", "Kalimantan Timur & Utara", "Asia/Makassar", -0.5022, 117.1536)
            in 78..79 -> PrefixRegion("Pontianak / Singkawang", "Kalimantan Barat", "Asia/Pontianak", -0.0263, 109.3425)
            in 80..82 -> PrefixRegion("Denpasar / Badung / Singaraja", "Bali", "Asia/Makassar", -8.6705, 115.2126)
            in 83..84 -> PrefixRegion("Mataram / Lombok / Sumbawa", "Nusa Tenggara Barat", "Asia/Makassar", -8.5833, 116.1167)
            in 85..87 -> PrefixRegion("Kupang / Flores / Sumba", "Nusa Tenggara Timur", "Asia/Makassar", -10.1772, 123.6070)
            in 90..92 -> PrefixRegion("Makassar / Parepare / Mamuju", "Sulawesi Selatan & Barat", "Asia/Makassar", -5.1477, 119.4327)
            93 -> PrefixRegion("Kendari / Baubau", "Sulawesi Tenggara", "Asia/Makassar", -3.9985, 122.5130)
            94 -> PrefixRegion("Palu & Sekitarnya", "Sulawesi Tengah", "Asia/Makassar", -0.9003, 119.8780)
            95 -> PrefixRegion("Manado / Bitung / Tomohon", "Sulawesi Utara", "Asia/Makassar", 1.4748, 124.8421)
            96 -> PrefixRegion("Gorontalo & Sekitarnya", "Gorontalo", "Asia/Makassar", 0.5435, 123.0568)
            97 -> PrefixRegion("Ambon / Ternate", "Maluku & Maluku Utara", "Asia/Jayapura", -3.6954, 128.1814)
            in 98..99 -> PrefixRegion("Jayapura / Sorong / Manokwari", "Papua & Papua Barat", "Asia/Jayapura", -2.5916, 140.6690)
            else -> return null
        }

        return PostalLocationResult(
            postalCode = clean,
            countryCode = "ID",
            areaOrDistrict = "",
            cityOrRegency = region.cityHint,
            provinceOrState = region.province,
            countryName = "Indonesia",
            displaySummary = "${region.cityHint}, ${region.province}, Indonesia",
            inferredTimeZoneId = region.tzId,
            approximateLat = region.approxLat,
            approximateLon = region.approxLon,
            sourceLabel = "Kode Pos Offline (Prefix ID)",
            isApproximateOffline = true
        )
    }

    fun inferTimeZoneFromLocation(
        countryCode: String,
        postalCode: String,
        provinceOrState: String,
        longitude: Double?
    ): String {
        if (countryCode.equals("ID", ignoreCase = true)) {
            resolveOfflineIndonesianPostalPrefix(postalCode)?.let { return it.inferredTimeZoneId }
            val provLower = provinceOrState.lowercase(Locale.US)
            return when {
                provLower.contains("papua") || provLower.contains("maluku") -> "Asia/Jayapura"
                provLower.contains("bali") ||
                    provLower.contains("nusa tenggara") ||
                    provLower.contains("sulawesi") ||
                    provLower.contains("gorontalo") ||
                    provLower.contains("kalimantan timur") ||
                    provLower.contains("kalimantan utara") ||
                    provLower.contains("kalimantan selatan") -> "Asia/Makassar"
                longitude != null && longitude >= 127.0 -> "Asia/Jayapura"
                longitude != null && longitude >= 114.2 -> "Asia/Makassar"
                else -> "Asia/Jakarta"
            }
        }
        return TimeZone.getDefault().id
    }
}
