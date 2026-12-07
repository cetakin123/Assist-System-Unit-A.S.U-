package com.example.core

import android.content.res.AssetManager

/**
 * Pengetahuan per aplikasi — konsep `knowledge/apps/<app>/APP.md` dari Mika
 * (github.com/wangzan101/mika, Apache-2.0), disederhanakan untuk A.S.U.
 *
 * File: `app/src/main/assets/knowledge/<nama>.md`. Baris pertama boleh berisi
 * `packages: com.whatsapp, com.whatsapp.w4b` untuk menyebut package yang dicakup;
 * tanpa baris itu, nama file dianggap nama package. Isi (Markdown biasa, tanpa kode)
 * hanya disuntikkan ke prompt saat aplikasi itu sedang tampil, jadi prompt tetap pendek.
 * Siapa pun bisa menambah aplikasi baru hanya dengan menulis file teks.
 */
object AppKnowledge {
    private const val DIR = "knowledge"
    private const val MAX_CHARS = 2500

    @Volatile
    private var index: Map<String, String>? = null // package → isi

    fun blockFor(assets: AssetManager?, activePackage: String): String {
        val text = forPackage(assets, activePackage) ?: return ""
        return "\n\n=== PENGETAHUAN APLIKASI ($activePackage) ===\n$text"
    }

    fun forPackage(assets: AssetManager?, activePackage: String): String? {
        val pkg = activePackage.trim()
        if (pkg.isEmpty() || assets == null) return null
        val map = index ?: load(assets).also { index = it }
        return map[pkg]
    }

    private fun load(assets: AssetManager): Map<String, String> {
        val files = runCatching { assets.list(DIR)?.toList() }.getOrNull().orEmpty()
            .filter { it.endsWith(".md") }
        val result = mutableMapOf<String, String>()
        for (file in files) {
            val raw = runCatching {
                assets.open("$DIR/$file").bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull() ?: continue
            val (packages, body) = parse(file.removeSuffix(".md"), raw)
            val trimmed = body.trim().take(MAX_CHARS)
            if (trimmed.isEmpty()) continue
            packages.forEach { result[it] = trimmed }
        }
        return result
    }

    /** Dipisah agar bisa dites tanpa Android. */
    internal fun parse(fileStem: String, raw: String): Pair<List<String>, String> {
        val lines = raw.lines()
        val first = lines.firstOrNull()?.trim().orEmpty()
        return if (first.startsWith("packages:", ignoreCase = true)) {
            val pkgs = first.substringAfter(':').split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
            pkgs to lines.drop(1).joinToString("\n")
        } else {
            listOf(fileStem) to raw
        }
    }
}
