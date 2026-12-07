package com.example.device

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import com.example.core.ToolExecutionResult
import kotlinx.coroutines.delay
import java.net.URLEncoder

/**
 * High-level intelligent device automation routines combining Android App Intents
 * with live AccessibilityService UI inspection and completion:
 * - Play songs/videos directly on YouTube
 * - Search & trigger app download/install in Google Play Store
 * - Open the browser and execute web searches or URL navigation
 */
object SmartAppActionsHelper {

    private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    private const val PLAYSTORE_PACKAGE = "com.android.vending"

    suspend fun playYouTube(
        context: Context,
        query: String,
        autoPlay: Boolean = true
    ): ToolExecutionResult {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return ToolExecutionResult.Failure("Judul lagu atau video YouTube wajib diisi.")
        }

        val ytInstalled = isPackageInstalled(context, YOUTUBE_PACKAGE)
        val encoded = URLEncoder.encode(cleanQuery, "UTF-8")

        // 1. Try direct MediaStore play-from-search intent for YouTube (often starts playback immediately)
        var launched = false
        if (ytInstalled) {
            val mediaPlayIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage(YOUTUBE_PACKAGE)
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, cleanQuery)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launched = AppLauncherHelper.tryStartActivity(context, mediaPlayIntent)

            if (!launched) {
                val ytSearchUrlIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://www.youtube.com/results?search_query=$encoded")
                ).apply {
                    setPackage(YOUTUBE_PACKAGE)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                launched = AppLauncherHelper.tryStartActivity(context, ytSearchUrlIntent)
            }
        } else {
            launched = WebBrowserTool.openUrlInBrowser(
                context,
                "https://www.youtube.com/results?search_query=$encoded"
            )
        }

        if (!launched) {
            return ToolExecutionResult.Failure("Gagal membuka YouTube untuk mencari '$cleanQuery'.")
        }

        val accService = AndeeAccessibilityService.instance
        if (autoPlay && accService != null) {
            delay(1900L)
            val dismissedOverlay = accService.dismissVisibleAdIfPossible()
            if (dismissedOverlay != null) {
                delay(450L)
            }
            val snapshot = accService.readScreenSnapshot(maxNodes = 40).lowercase()
            val alreadyPlaying = snapshot.contains("player_view") ||
                snapshot.contains("watch_player") ||
                snapshot.contains("jeda video") ||
                snapshot.contains("pause video")
            if (alreadyPlaying) {
                val skippedPreRoll = accService.dismissVisibleAdIfPossible()
                val adNote = if (skippedPreRoll != null) " (iklan pra-putar dilewati)" else ""
                return ToolExecutionResult.Success("Memutar '$cleanQuery' langsung di YouTube$adNote.")
            }

            // Otherwise tap the top non-ad organic video result card
            val tapped = accService.tapFirstContentResult(cleanQuery)
            if (tapped) {
                delay(1100L)
                val skippedPreRoll = accService.dismissVisibleAdIfPossible()
                val adNote = if (skippedPreRoll != null) " dan melewati iklan" else ""
                return ToolExecutionResult.Success(
                    "Membuka pencarian YouTube '$cleanQuery' dan memutar video hasil teratas$adNote."
                )
            }
        }

        return ToolExecutionResult.Success(
            "Membuka pencarian '$cleanQuery' di YouTube. Kamu bisa ketuk atau perintahkan video mana yang ingin diputar."
        )
    }

    suspend fun installFromPlayStore(
        context: Context,
        appQuery: String,
        autoInstall: Boolean = true
    ): ToolExecutionResult {
        val cleanApp = appQuery.trim()
        if (cleanApp.isEmpty()) {
            return ToolExecutionResult.Failure("Nama aplikasi untuk Play Store wajib diisi.")
        }

        val encoded = URLEncoder.encode(cleanApp, "UTF-8")
        val playInstalled = isPackageInstalled(context, PLAYSTORE_PACKAGE)

        val marketIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("market://search?q=$encoded&c=apps")
        ).apply {
            if (playInstalled) setPackage(PLAYSTORE_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        var launched = AppLauncherHelper.tryStartActivity(context, marketIntent)
        if (!launched) {
            val webPlayIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/search?q=$encoded&c=apps")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launched = AppLauncherHelper.tryStartActivity(context, webPlayIntent)
        }

        if (!launched) {
            return ToolExecutionResult.Failure("Gagal membuka Google Play Store untuk '$cleanApp'.")
        }

        val accService = AndeeAccessibilityService.instance
        if (autoInstall && accService != null) {
            delay(1900L)
            if (accService.dismissVisibleAdIfPossible() != null) {
                delay(400L)
            }
            val preScreen = accService.readScreenSnapshot(maxNodes = 45).lowercase()

            // First check if the app is already installed ("Open"/"Buka" without "Install"/"Pasang")
            val installKeywords = listOf("install", "pasang", "get", "dapatkan", "update", "perbarui")
            val priceExclude = listOf("rp", "$", "usd", "idr", "buy", "beli", "uninstall", "copot")

            // Try opening the top organic app card first (skipping sponsored app ads)
            val tappedAppCard = accService.tapFirstContentResult(cleanApp)
            if (tappedAppCard) {
                delay(1600L)
            }

            val tappedInstallLabel = accService.findAndTapButtonByKeywords(
                keywords = installKeywords,
                excludeKeywords = priceExclude
            )
            if (tappedInstallLabel != null) {
                return ToolExecutionResult.Success(
                    "Membuka '$cleanApp' di Play Store dan menekan tombol '$tappedInstallLabel' untuk mengunduh aplikasi."
                )
            }

            val postScreen = accService.readScreenSnapshot(maxNodes = 45).lowercase()
            if (postScreen.contains("uninstall") || postScreen.contains("copot pemasangan") || preScreen.contains("terpasang")) {
                return ToolExecutionResult.Success(
                    "Aplikasi '$cleanApp' sudah terbuka di Play Store dan tampak sudah terpasang di perangkat."
                )
            }
        }

        return ToolExecutionResult.Success(
            "Membuka halaman pencarian '$cleanApp' di Google Play Store."
        )
    }

    fun openBrowserAndSearch(context: Context, queryOrUrl: String): ToolExecutionResult {
        val clean = queryOrUrl.trim()
        if (clean.isEmpty()) {
            return ToolExecutionResult.Failure("Kata kunci pencarian atau URL browser wajib diisi.")
        }
        return if (WebBrowserTool.searchInBrowser(context, clean)) {
            ToolExecutionResult.Success("Membuka browser untuk mencari '$clean'.")
        } else {
            ToolExecutionResult.Failure("Tidak dapat membuka browser untuk '$clean'.")
        }
    }

    private fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        }.getOrDefault(false)
    }
}
