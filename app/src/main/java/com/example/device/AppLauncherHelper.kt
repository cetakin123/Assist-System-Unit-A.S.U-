package com.example.device

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.provider.Settings

data class AppLaunchResult(
    val launched: Boolean,
    val detail: String
)

data class InstalledAppInfo(
    val label: String,
    val packageName: String
)

/**
 * Reliable app resolver and launcher for Android 11-16:
 * - Queries all launcher activities with MATCH_ALL
 * - Maps Indonesian <-> English app names & common shorthand aliases
 * - Scores exact/prefix/substring matches cleanly
 * - Launches via explicit ComponentName + AccessibilityService context / BAL-allowed PendingIntent fallback
 */
object AppLauncherHelper {

    private val aliasMap: Map<String, List<String>> = mapOf(
        "pengaturan" to listOf("settings", "setelan", "com.android.settings"),
        "setelan" to listOf("settings", "pengaturan", "com.android.settings"),
        "setting" to listOf("settings", "com.android.settings"),
        "kamera" to listOf("camera", "kamera"),
        "pesan" to listOf("messages", "messaging", "sms"),
        "sms" to listOf("messages", "messaging"),
        "telepon" to listOf("phone", "dialer", "contacts"),
        "panggilan" to listOf("phone", "dialer"),
        "jam" to listOf("clock", "deskclock", "alarm"),
        "alarm" to listOf("clock", "deskclock"),
        "kalkulator" to listOf("calculator", "calc"),
        "kalender" to listOf("calendar"),
        "kontak" to listOf("contacts", "people"),
        "galeri" to listOf("gallery", "photos", "google photos"),
        "foto" to listOf("photos", "gallery"),
        "file" to listOf("files", "file manager", "my files"),
        "berkas" to listOf("files", "file manager", "my files"),
        "browser" to listOf("chrome", "browser", "firefox", "edge", "opera"),
        "peramban" to listOf("chrome", "browser"),
        "internet" to listOf("chrome", "browser", "samsung internet"),
        "wa" to listOf("whatsapp", "com.whatsapp"),
        "whatsapp" to listOf("whatsapp", "com.whatsapp", "com.whatsapp.w4b"),
        "yt" to listOf("youtube", "com.google.android.youtube"),
        "youtube" to listOf("youtube", "com.google.android.youtube"),
        "ig" to listOf("instagram", "com.instagram.android"),
        "instagram" to listOf("instagram", "com.instagram.android"),
        "tt" to listOf("tiktok", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "tiktok" to listOf("tiktok", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "fb" to listOf("facebook", "com.facebook.katana", "com.facebook.lite"),
        "tg" to listOf("telegram", "org.telegram.messenger"),
        "telegram" to listOf("telegram", "org.telegram.messenger"),
        "playstore" to listOf("play store", "google play store", "com.android.vending"),
        "play store" to listOf("play store", "google play store", "com.android.vending"),
        "peta" to listOf("maps", "google maps", "com.google.android.apps.maps"),
        "maps" to listOf("maps", "google maps", "com.google.android.apps.maps"),
        "email" to listOf("gmail", "mail", "email", "com.google.android.gm"),
        "gmail" to listOf("gmail", "com.google.android.gm"),
        "musik" to listOf("yt music", "youtube music", "spotify", "music"),
        "spotify" to listOf("spotify", "com.spotify.music"),
        "catatan" to listOf("keep notes", "notes", "keep"),
        "jam tangan" to listOf("wear", "watch")
    )

    /** Hasil pencocokan nama aplikasi ke activity launcher-nya. */
    data class LauncherMatch(val component: ComponentName, val label: String)

    /**
     * Mengembalikan daftar aplikasi terpasang yang memiliki ikon launcher, diurutkan alfabetis.
     */
    fun getInstalledLauncherApps(context: Context): List<InstalledAppInfo> {
        val pm = context.packageManager
        val ownPackage = context.packageName
        return queryLauncherApps(pm)
            .mapNotNull { info ->
                val activity = info.activityInfo ?: return@mapNotNull null
                val pkg = activity.packageName?.trim().orEmpty()
                if (pkg.isBlank() || pkg == ownPackage) return@mapNotNull null
                val label = runCatching { info.loadLabel(pm)?.toString()?.trim().orEmpty() }
                    .getOrDefault("")
                    .ifBlank { pkg }
                InstalledAppInfo(label = label, packageName = pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    /**
     * Mengembalikan nama tampilan aplikasi bila [packageOrName] dikenali sebagai aplikasi terpasang.
     */
    fun resolveAppLabel(context: Context, packageOrName: String): String? {
        val clean = packageOrName.trim()
        if (clean.isBlank()) return null
        return resolveLauncherComponent(context, clean)?.label
    }

    /**
     * Mencari activity launcher terbaik untuk [appNameOrPackage] tanpa membukanya.
     * Dipakai juga oleh layar latar belakang (aplikasi dibuka dengan `am start --display`).
     */
    fun resolveLauncherComponent(context: Context, appNameOrPackage: String): LauncherMatch? {
        val query = appNameOrPackage.trim().lowercase()
        if (query.isBlank()) return null
        val pm = context.packageManager
        val (best, label) = findBestMatch(pm, queryLauncherApps(pm), query) ?: return null
        return LauncherMatch(ComponentName(best.activityInfo.packageName, best.activityInfo.name), label)
    }

    private fun queryLauncherApps(pm: PackageManager): List<ResolveInfo> {
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    mainIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
            }
        }.getOrDefault(emptyList())
    }

    private fun searchTermsFor(query: String): List<String> = buildList {
        add(query)
        val collapsed = query.replace(" ", "")
        if (collapsed != query) add(collapsed)
        aliasMap[query]?.let { addAll(it) }
        aliasMap.entries.forEach { (k, values) ->
            if (query.contains(k)) addAll(values)
        }
    }.distinct()

    private fun findBestMatch(pm: PackageManager, apps: List<ResolveInfo>, query: String): Pair<ResolveInfo, String>? {
        val searchTerms = searchTermsFor(query)
        var bestMatch: ResolveInfo? = null
        var bestScore = 0
        var bestLabel = ""

        for (info in apps) {
            val activityInfo = info.activityInfo ?: continue
            val pkg = activityInfo.packageName.lowercase()
            val label = runCatching { info.loadLabel(pm)?.toString()?.trim().orEmpty() }.getOrDefault("")
            val labelLower = label.lowercase()
            val labelCollapsed = labelLower.replace(" ", "")

            var score = 0
            for (term in searchTerms) {
                val termWeight = if (term == query) 10 else 0
                val candidateScore = when {
                    pkg == term -> 100 + termWeight
                    labelLower == term -> 95 + termWeight
                    labelCollapsed == term -> 90 + termWeight
                    labelLower.startsWith(term) -> 75 + termWeight
                    labelLower.split(" ", "-", "_").any { it == term } -> 70 + termWeight
                    labelLower.contains(term) -> 55 + termWeight
                    pkg.endsWith(".$term") -> 50 + termWeight
                    pkg.contains(term) -> 35 + termWeight
                    else -> 0
                }
                if (candidateScore > score) score = candidateScore
            }

            if (score > bestScore) {
                bestScore = score
                bestMatch = info
                bestLabel = label.ifBlank { activityInfo.packageName }
            }
        }
        return bestMatch?.let { it to bestLabel }
    }

    fun launchApp(context: Context, appNameOrPackage: String): AppLaunchResult {
        val rawQuery = appNameOrPackage.trim()
        val query = rawQuery.lowercase()
        if (query.isBlank()) {
            return AppLaunchResult(false, "Nama aplikasi kosong.")
        }

        val pm = context.packageManager
        val apps = queryLauncherApps(pm)
        val searchTerms = searchTermsFor(query)
        val found = findBestMatch(pm, apps, query)
        val bestMatch: ResolveInfo? = found?.first
        val bestLabel = found?.second.orEmpty()

        if (bestMatch != null) {
            val pkg = bestMatch.activityInfo.packageName
            val cls = bestMatch.activityInfo.name

            val explicitIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName(pkg, cls)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }

            if (tryStartActivity(context, explicitIntent)) {
                return AppLaunchResult(true, "Membuka aplikasi '$bestLabel' ($pkg).")
            }

            val pkgLaunchIntent = pm.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            if (pkgLaunchIntent != null && tryStartActivity(context, pkgLaunchIntent)) {
                return AppLaunchResult(true, "Membuka aplikasi '$bestLabel' ($pkg).")
            }
        }

        // Direct system Settings fallback if user asked for settings/pengaturan
        if (searchTerms.any { it == "settings" || it == "pengaturan" || it == "setelan" || it == "com.android.settings" }) {
            val settingsIntent = Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, settingsIntent)) {
                return AppLaunchResult(true, "Membuka Pengaturan perangkat.")
            }
        }

        val sampleApps = apps
            .mapNotNull { info ->
                runCatching { info.loadLabel(pm)?.toString()?.trim()?.takeIf(String::isNotBlank) }.getOrNull()
            }
            .distinct()
            .sorted()
            .take(16)
        val hint = if (sampleApps.isEmpty()) {
            "Tidak ada aplikasi launcher yang terdeteksi."
        } else {
            "Aplikasi terpasang yang tersedia: ${sampleApps.joinToString(", ")}"
        }
        return AppLaunchResult(false, "Aplikasi '$rawQuery' tidak ditemukan atau gagal dibuka. $hint")
    }

    fun tryStartActivity(context: Context, intent: Intent): Boolean {
        // 1. Direct startActivity (AccessibilityService & overlay Services have BAL privilege)
        val directOk = runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (directOk) return true

        // 2. Android 14+ PendingIntent with explicit Background Activity Start allowance
        return runCatching {
            val pending = PendingIntent.getActivity(
                context,
                intent.component?.className?.hashCode() ?: 77,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val options = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                    .toBundle()
                pending.send(context, 0, null, null, null, null, options)
            } else {
                pending.send()
            }
            true
        }.getOrDefault(false)
    }
}
