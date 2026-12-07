package com.example.device

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class GitHubRepoSummary(
    val fullName: String,
    val description: String,
    val defaultBranch: String,
    val isPrivate: Boolean
)

data class GitHubReleaseInfo(
    val repoFullName: String,
    val tagName: String,
    val releaseName: String,
    val body: String,
    val htmlUrl: String,
    val publishedAt: String,
    val apkAssetName: String?,
    val apkBrowserDownloadUrl: String?,
    val apkApiAssetUrl: String?,
    val apkSizeBytes: Long,
    val isUpdateAvailable: Boolean,
    val remoteVersionCode: Long? = null
)

sealed interface ApkInstallOutcome {
    data object InstallerLaunched : ApkInstallOutcome
    data class NeedsUnknownSourcePermission(val apkFile: File) : ApkInstallOutcome
    data class SignatureMismatch(
        val apkFile: File,
        val installedSha256: String,
        val downloadedSha256: String
    ) : ApkInstallOutcome
}

object GitHubAppUpdater {
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /**
     * Parses inputs such as:
     * - "owner/repo"
     * - "https://github.com/owner/repo"
     * - "https://github.com/owner/repo/releases"
     * Returns null if input is only a username without a repository path.
     */
    fun parseGitHubRepoInput(raw: String): Pair<String, String>? {
        val cleaned = raw.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .removePrefix("github.com/")
            .trim('/')
            .removeSuffix(".git")
        if (cleaned.isBlank()) return null
        val parts = cleaned.split('/').filter { it.isNotBlank() }
        if (parts.size < 2) return null
        return parts[0] to parts[1]
    }

    fun parseGitHubUsernameOnly(raw: String): String? {
        val cleaned = raw.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .removePrefix("github.com/")
            .trim('/')
        if (cleaned.isBlank() || cleaned.contains('/')) return null
        return cleaned
    }

    fun isRemoteVersionNewer(
        remoteTag: String,
        localVersionName: String,
        remoteVersionCode: Long? = null,
        localVersionCode: Long? = null
    ): Boolean {
        if (remoteVersionCode != null && localVersionCode != null &&
            remoteVersionCode > 0L && localVersionCode > 0L
        ) {
            if (remoteVersionCode > localVersionCode) return true
            if (remoteVersionCode < localVersionCode) return false
        }
        val remoteParts = extractVersionSegments(remoteTag)
        val localParts = extractVersionSegments(localVersionName)
        if (remoteParts.isEmpty()) return false
        if (localParts.isEmpty()) return remoteTag.isNotBlank()
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }

    fun compareVersionTags(a: String, b: String): Int {
        val partsA = extractVersionSegments(a)
        val partsB = extractVersionSegments(b)
        val maxLen = maxOf(partsA.size, partsB.size)
        for (i in 0 until maxLen) {
            val va = partsA.getOrElse(i) { 0 }
            val vb = partsB.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun parseVersionCodeFromNotes(body: String): Long? {
        if (body.isBlank()) return null
        val match = Regex("versionCode\\s*[:=]?\\s*(\\d+)", RegexOption.IGNORE_CASE).find(body)
        return match?.groupValues?.getOrNull(1)?.toLongOrNull()
    }

    fun hasSignatureConflict(
        installedCerts: Set<String>,
        archiveCerts: Set<String>
    ): Boolean {
        if (installedCerts.isEmpty() || archiveCerts.isEmpty()) return false
        return installedCerts.intersect(archiveCerts).isEmpty()
    }

    fun isVersionDowngrade(installedVersionCode: Long, archiveVersionCode: Long): Boolean {
        if (installedVersionCode <= 0L || archiveVersionCode <= 0L) return false
        return archiveVersionCode < installedVersionCode
    }

    private fun extractVersionSegments(raw: String): List<Int> {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
        return Regex("\\d+")
            .findAll(cleaned)
            .mapNotNull { it.value.toIntOrNull() }
            .toList()
    }

    suspend fun discoverRepositoriesForUser(
        username: String,
        token: String = ""
    ): Result<List<GitHubRepoSummary>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUser = username.trim()
            require(cleanUser.isNotBlank()) { "Username GitHub tidak boleh kosong." }

            val url = if (token.isNotBlank()) {
                "https://api.github.com/user/repos?sort=updated&per_page=20&affiliation=owner"
            } else {
                "https://api.github.com/users/$cleanUser/repos?sort=updated&per_page=15"
            }
            val req = buildGitHubRequest(url, token)
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("GitHub API HTTP ${resp.code}: ${extractGitHubError(body)}")
                }
                val arr = JSONArray(body)
                val list = mutableListOf<GitHubRepoSummary>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val fullName = obj.optString("full_name")
                    if (token.isNotBlank() && !fullName.startsWith("$cleanUser/", ignoreCase = true)) {
                        continue
                    }
                    list.add(
                        GitHubRepoSummary(
                            fullName = fullName,
                            description = obj.optString("description").takeIf { it != "null" }.orEmpty(),
                            defaultBranch = obj.optString("default_branch", "main"),
                            isPrivate = obj.optBoolean("private", false)
                        )
                    )
                }
                if (list.isEmpty() && token.isNotBlank()) {
                    val publicReq = buildGitHubRequest(
                        "https://api.github.com/users/$cleanUser/repos?sort=updated&per_page=15",
                        token
                    )
                    httpClient.newCall(publicReq).execute().use { pubResp ->
                        if (pubResp.isSuccessful) {
                            val pubArr = JSONArray(pubResp.body?.string().orEmpty())
                            for (i in 0 until pubArr.length()) {
                                val obj = pubArr.getJSONObject(i)
                                list.add(
                                    GitHubRepoSummary(
                                        fullName = obj.optString("full_name"),
                                        description = obj.optString("description").takeIf { it != "null" }.orEmpty(),
                                        defaultBranch = obj.optString("default_branch", "main"),
                                        isPrivate = obj.optBoolean("private", false)
                                    )
                                )
                            }
                        }
                    }
                }
                list.sortedByDescending {
                    val lower = it.fullName.lowercase()
                    lower.contains("asu") || lower.contains("andee") || lower.contains("agent")
                }
            }
        }
    }

    suspend fun fetchLatestRelease(
        owner: String,
        repo: String,
        localVersionName: String,
        localVersionCode: Long? = null,
        token: String = ""
    ): Result<GitHubReleaseInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val listUrl = "https://api.github.com/repos/$owner/$repo/releases?per_page=20"
            val listReq = buildGitHubRequest(listUrl, token)
            val releaseObj: JSONObject = httpClient.newCall(listReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val arr = JSONArray(body)
                    val nonDrafts = (0 until arr.length())
                        .map { arr.getJSONObject(it) }
                        .filterNot { it.optBoolean("draft", false) }
                    if (nonDrafts.isEmpty()) {
                        throw IllegalStateException("Belum ada GitHub Release (APK) pada repositori $owner/$repo.")
                    }
                    val withApk = nonDrafts.filter { rel ->
                        val assets = rel.optJSONArray("assets") ?: JSONArray()
                        (0 until assets.length()).any { idx ->
                            assets.getJSONObject(idx).optString("name").endsWith(".apk", ignoreCase = true)
                        }
                    }
                    val pool = withApk.ifEmpty { nonDrafts }
                    pool.maxWithOrNull { a, b ->
                        val tagA = a.optString("tag_name").ifBlank { a.optString("name") }
                        val tagB = b.optString("tag_name").ifBlank { b.optString("name") }
                        val cmp = compareVersionTags(tagA, tagB)
                        if (cmp != 0) cmp
                        else a.optString("published_at").compareTo(b.optString("published_at"))
                    } ?: nonDrafts.first()
                } else {
                    val latestUrl = "https://api.github.com/repos/$owner/$repo/releases/latest"
                    val latestReq = buildGitHubRequest(latestUrl, token)
                    httpClient.newCall(latestReq).execute().use { latResp ->
                        val latBody = latResp.body?.string().orEmpty()
                        if (!latResp.isSuccessful) {
                            throw IllegalStateException("Gagal memeriksa GitHub Release (HTTP ${latResp.code}): ${extractGitHubError(latBody)}")
                        }
                        JSONObject(latBody)
                    }
                }
            }

            val tagName = releaseObj.optString("tag_name").ifBlank { releaseObj.optString("name") }
            val releaseName = releaseObj.optString("name").ifBlank { tagName }
            val releaseNotes = releaseObj.optString("body").takeIf { it != "null" }.orEmpty()
            val htmlUrl = releaseObj.optString("html_url")
            val publishedAt = releaseObj.optString("published_at").take(10)
            val remoteVersionCode = parseVersionCodeFromNotes(releaseNotes)

            val assets = releaseObj.optJSONArray("assets") ?: JSONArray()
            var apkName: String? = null
            var apkBrowserUrl: String? = null
            var apkApiUrl: String? = null
            var apkSize = 0L
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkName = name
                    apkBrowserUrl = asset.optString("browser_download_url")
                    apkApiUrl = asset.optString("url")
                    apkSize = asset.optLong("size", 0L)
                    break
                }
            }

            GitHubReleaseInfo(
                repoFullName = "$owner/$repo",
                tagName = tagName,
                releaseName = releaseName,
                body = releaseNotes,
                htmlUrl = htmlUrl,
                publishedAt = publishedAt,
                apkAssetName = apkName,
                apkBrowserDownloadUrl = apkBrowserUrl,
                apkApiAssetUrl = apkApiUrl,
                apkSizeBytes = apkSize,
                isUpdateAvailable = isRemoteVersionNewer(
                    remoteTag = tagName,
                    localVersionName = localVersionName,
                    remoteVersionCode = remoteVersionCode,
                    localVersionCode = localVersionCode
                ),
                remoteVersionCode = remoteVersionCode
            )
        }
    }

    suspend fun downloadAndInstallApk(
        context: Context,
        release: GitHubReleaseInfo,
        token: String = "",
        onProgress: (Int) -> Unit
    ): Result<ApkInstallOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val apiAssetUrl = release.apkApiAssetUrl?.takeIf { it.isNotBlank() }
            val useApiAsset = token.isNotBlank() && apiAssetUrl != null
            val downloadUrl = if (useApiAsset) {
                apiAssetUrl
            } else {
                release.apkBrowserDownloadUrl
                    ?: throw IllegalStateException("Release ${release.tagName} tidak memiliki file .apk untuk diinstal langsung.")
            }

            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val safeFileName = (release.apkAssetName ?: "asu-${release.tagName}.apk")
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val apkFile = File(updatesDir, safeFileName)
            if (apkFile.exists()) apkFile.delete()

            val reqBuilder = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "ASU-Android-Agent")
            if (useApiAsset) {
                reqBuilder.header("Accept", "application/octet-stream")
            }
            if (token.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${token.trim()}")
            }

            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Gagal mengunduh APK (HTTP ${resp.code}).")
                }
                val body = resp.body ?: throw IllegalStateException("Respon APK kosong.")
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                var downloaded = 0L
                val buffer = ByteArray(16 * 1024)
                body.byteStream().use { input ->
                    FileOutputStream(apkFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                onProgress(pct)
                            }
                        }
                        output.flush()
                    }
                }
            }
            onProgress(100)

            validateDownloadedApk(context, apkFile, release.apkSizeBytes)

            withContext(Dispatchers.Main) {
                launchApkInstaller(context, apkFile, ignoreSignatureCheck = false)
            }
        }
    }

    private fun validateDownloadedApk(context: Context, apkFile: File, expectedSizeBytes: Long) {
        if (!apkFile.exists() || apkFile.length() < 100_000L) {
            throw IllegalStateException("File APK yang diunduh tidak valid atau terpotong.")
        }
        if (expectedSizeBytes > 0L && apkFile.length() != expectedSizeBytes) {
            throw IllegalStateException(
                "Ukuran APK terpotong (${apkFile.length()} / $expectedSizeBytes byte). Coba unduh ulang."
            )
        }
        val pm = context.packageManager
        val flags = signingPackageInfoFlags()
        val archiveInfo = getArchivePackageInfo(pm, apkFile.absolutePath, flags)
            ?: throw IllegalStateException("File yang diunduh bukan paket APK Android yang valid (cek koneksi atau token GitHub).")

        if (archiveInfo.packageName != context.packageName) {
            throw IllegalStateException(
                "ID paket APK (${archiveInfo.packageName}) tidak cocok dengan aplikasi ini (${context.packageName})."
            )
        }

        val installedInfo = getInstalledPackageInfo(pm, context.packageName, 0)
        if (installedInfo != null) {
            val installedCode = PackageInfoCompat.getLongVersionCode(installedInfo)
            val archiveCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
            if (isVersionDowngrade(installedCode, archiveCode)) {
                throw IllegalStateException(
                    "Versi build APK ($archiveCode) lebih rendah dari versi terpasang ($installedCode), sehingga Android menolak menimpa."
                )
            }
        }
    }

    fun launchApkInstaller(
        context: Context,
        apkFile: File,
        ignoreSignatureCheck: Boolean = false
    ): ApkInstallOutcome {
        if (!ignoreSignatureCheck) {
            val pm = context.packageManager
            val flags = signingPackageInfoFlags()
            val installedInfo = getInstalledPackageInfo(pm, context.packageName, flags)
            val archiveInfo = getArchivePackageInfo(pm, apkFile.absolutePath, flags)
            val installedCerts = extractCertSha256Set(installedInfo)
            val archiveCerts = extractCertSha256Set(archiveInfo)
            if (hasSignatureConflict(installedCerts, archiveCerts)) {
                return ApkInstallOutcome.SignatureMismatch(
                    apkFile = apkFile,
                    installedSha256 = installedCerts.firstOrNull().orEmpty(),
                    downloadedSha256 = archiveCerts.firstOrNull().orEmpty()
                )
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            return ApkInstallOutcome.NeedsUnknownSourcePermission(apkFile)
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
        return ApkInstallOutcome.InstallerLaunched
    }

    fun openAppDetailsSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun openUnknownAppSourcesSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun openReleaseInBrowser(context: Context, url: String) {
        if (url.isBlank()) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    @Suppress("DEPRECATION")
    private fun signingPackageInfoFlags(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfo(pm: PackageManager, pkg: String, flags: Int): PackageInfo? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageInfo(pkg, flags)
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(pm: PackageManager, path: String, flags: Int): PackageInfo? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageArchiveInfo(path, flags)
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun extractCertSha256Set(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            info.signatures
        } ?: return emptySet()

        val digest = MessageDigest.getInstance("SHA-256")
        return signatures.mapNotNull { sig ->
            runCatching {
                digest.digest(sig.toByteArray()).joinToString(":") { b -> "%02X".format(b) }
            }.getOrNull()
        }.toSet()
    }

    private fun buildGitHubRequest(url: String, token: String): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("Cache-Control", "no-cache, no-store")
            .header("Pragma", "no-cache")
            .header("User-Agent", "ASU-Android-Agent")
        if (token.isNotBlank()) {
            builder.header("Authorization", "Bearer ${token.trim()}")
        }
        return builder.build()
    }

    private fun extractGitHubError(body: String): String {
        return runCatching {
            JSONObject(body).optString("message").takeIf { it.isNotBlank() }
        }.getOrNull() ?: body.take(120).ifBlank { "Error tidak diketahui" }
    }
}
