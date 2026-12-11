package com.example.core

/**
 * Standardized Body-Brain tool contract mirroring kuafuai/andee's ToolSchemas.
 * Supports filtering out local-only privacy tools (notebook/vault) via forExternalHub().
 */
data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: Map<String, String>,
    val isPrivateLocalOnly: Boolean = false
)

object ToolSchemas {
    val allTools: List<ToolSpec> = listOf(
        ToolSpec(
            name = "read_screen",
            description = "Membaca ulang hierarki UI (accessibility tree) di layar saat ini.",
            parameters = emptyMap()
        ),
        ToolSpec(
            name = "tap_node",
            description = "Mengetuk elemen UI. UTAMAKAN nomor elemen dari snapshot layar: query=\"#12\" (paling akurat). Teks/desc/viewId hanya bila nomor tidak tersedia.",
            parameters = mapOf("query" to "Nomor elemen \"#12\" (disarankan) atau teks/ID target di layar")
        ),
        ToolSpec(
            name = "tap_xy",
            description = "Mengetuk koordinat piksel x dan y di layar.",
            parameters = mapOf("x" to "Koordinat X", "y" to "Koordinat Y")
        ),
        ToolSpec(
            name = "long_press",
            description = "Menahan sentuhan (long press) pada elemen UI atau koordinat x, y.",
            parameters = mapOf("query" to "Nomor elemen \"#12\" atau teks/ID elemen target (opsional)", "x" to "Koordinat X (opsional)", "y" to "Koordinat Y (opsional)")
        ),
        ToolSpec(
            name = "drag_drop",
            description = "Menyeret dan menjatuhkan (drag & drop) dari koordinat awal ke koordinat tujuan.",
            parameters = mapOf("start_x" to "X awal", "start_y" to "Y awal", "end_x" to "X tujuan", "end_y" to "Y tujuan")
        ),
        ToolSpec(
            name = "drag_node",
            description = "Menyeret elemen UI dari satu teks/node ke node tujuan lain di layar.",
            parameters = mapOf("from_query" to "Nomor \"#n\" atau teks/ID elemen yang diseret", "to_query" to "Nomor \"#n\" atau teks/ID elemen/area tujuan")
        ),
        ToolSpec(
            name = "swipe",
            description = "Mengusap layar secara bebas dari titik awal ke titik tujuan.",
            parameters = mapOf("start_x" to "X awal", "start_y" to "Y awal", "end_x" to "X tujuan", "end_y" to "Y tujuan")
        ),
        ToolSpec(
            name = "type_text",
            description = "Menulis/mengetik teks secara otomatis ke kolom input (mendukung tempel otomatis dan kirim/Enter).",
            parameters = mapOf("text" to "Teks untuk ditulis", "target" to "Nomor kolom \"#n\" (disarankan) atau label/hint kolom target (opsional)", "submit" to "true jika ingin otomatis menekan Kirim/Enter")
        ),
        ToolSpec(
            name = "fill_secret",
            description = "Mengisi kredensial/sandi terenkripsi dari Vault ke kolom sandi/input tanpa membaca nilai aslinya.",
            parameters = mapOf(
                "label" to "Label kredensial dari daftar Vault",
                "target" to "Label/hint kolom sandi di layar (opsional)",
                "fill_account_hint" to "true jika ingin mengisi kolom email/username dari accountHint terlebih dahulu bila terlihat (opsional)"
            ),
            isPrivateLocalOnly = true
        ),
        ToolSpec(
            name = "save_vault_secret",
            description = "Menyimpan dan mengenkripsi sandi/PIN/kredensial baru ke Vault KeyStore lokal atas permintaan langsung pengguna.",
            parameters = mapOf(
                "label" to "Label unik kredensial (mis. gmail_utama atau pin_bca)",
                "account_hint" to "Petunjuk akun non-rahasia (mis. email atau username)",
                "secret" to "Nilai sandi atau PIN yang akan dienkripsi ke Vault"
            ),
            isPrivateLocalOnly = true
        ),
        ToolSpec(
            name = "scroll",
            description = "Menggulir layar ke arah up, down, left, atau right.",
            parameters = mapOf("direction" to "up | down | left | right")
        ),
        ToolSpec(
            name = "global_action",
            description = "Menjalankan tombol & aksi sistem: back, home, recents, notifications, quick_settings, power_dialog, lock_screen, screenshot, all_apps.",
            parameters = mapOf("action" to "back | home | recents | notifications | quick_settings | power_dialog | lock_screen | screenshot | all_apps")
        ),
        ToolSpec(
            name = "system_control",
            description = "Mengatur dan menseting sistem HP: volume, mute, mode dering, senter, atau buka panel Wi-Fi, internet, bluetooth, tampilan, baterai, lokasi, mode pesawat, nfc, waktu, bahasa, penyimpanan.",
            parameters = mapOf("action" to "volume_up | volume_down | volume_set | mute | unmute | ringer_mode | flashlight_on | flashlight_off | wifi | internet | bluetooth | sound | volume_panel | display | battery | location | airplane | nfc | hotspot | date_time | language | apps | storage | security | settings", "value" to "Nilai opsional (mis. 60 untuk volume_set, vibrate/silent/normal untuk ringer_mode)")
        ),
        ToolSpec(
            name = "open_app",
            description = "Membuka aplikasi terpasang berdasarkan nama aplikasi (Indonesia/Inggris) atau package name.",
            parameters = mapOf("app_name" to "Nama aplikasi atau package")
        ),
        ToolSpec(
            name = "web_search",
            description = "Mencari informasi terbaru, berita, fakta, atau jawaban di internet via web search.",
            parameters = mapOf("query" to "Kata kunci pencarian web")
        ),
        ToolSpec(
            name = "fetch_webpage",
            description = "Membuka dan membaca isi teks halaman web dari URL untuk dirangkum.",
            parameters = mapOf("url" to "URL halaman web http/https")
        ),
        ToolSpec(
            name = "open_url",
            description = "Membuka tautan URL langsung di browser perangkat pengguna.",
            parameters = mapOf("url" to "URL tujuan")
        ),
        ToolSpec(
            name = "play_youtube",
            description = "Mencari lalu langsung memutar lagu, musik, atau video di aplikasi YouTube secara otomatis.",
            parameters = mapOf(
                "query" to "Judul lagu, artis, atau video yang ingin diputar",
                "auto_play" to "true untuk langsung memutar hasil teratas (default true)"
            )
        ),
        ToolSpec(
            name = "playstore_install",
            description = "Membuka Google Play Store, mencari aplikasi, masuk ke halaman aplikasi teratas, dan otomatis menekan tombol Install/Pasang jika gratis.",
            parameters = mapOf(
                "app_name" to "Nama aplikasi yang ingin diunduh atau diperbarui",
                "auto_install" to "true untuk otomatis menekan Install/Pasang (default true)"
            )
        ),
        ToolSpec(
            name = "browser_search",
            description = "Membuka aplikasi browser di layar dan langsung mencari kata kunci di Google atau membuka alamat URL.",
            parameters = mapOf("query" to "Kata kunci pencarian atau alamat website")
        ),
        ToolSpec(
            name = "scroll_and_tap",
            description = "Menggulir layar otomatis hingga menemukan elemen target lalu mengetuknya.",
            parameters = mapOf(
                "query" to "Teks atau label elemen yang dicari (elemen di luar layar belum punya nomor, jadi pakai teks)",
                "direction" to "Arah gulir: down | up | left | right (default down)"
            )
        ),
        ToolSpec(
            name = "tap_first_result",
            description = "Mengetuk kartu konten/hasil pencarian teratas di layar (melewati kotak pencarian dan iklan).",
            parameters = mapOf("query" to "Kata kunci opsional untuk memprioritaskan hasil")
        ),
        ToolSpec(
            name = "wait_and_read",
            description = "Menunggu beberapa detik agar halaman/aplikasi selesai memuat lalu membaca ulang layar.",
            parameters = mapOf("seconds" to "Lama tunggu dalam detik (0.5 - 5.0, default 1.5)")
        ),
        ToolSpec(
            name = "ask_user_confirmation",
            description = "Menampilkan overlay konfirmasi atau permintaan bantuan lanjutan langsung di atas layar yang sedang dikendalikan, lalu menunggu keputusan pengguna (Setuju / Bantuan Lanjutan / Batalkan).",
            parameters = mapOf(
                "title" to "Judul konfirmasi atau kendala",
                "message" to "Pertanyaan konfirmasi atau bantuan apa yang diperlukan dari pengguna",
                "confirm_label" to "Label tombol konfirmasi (opsional, default Ya, Lanjutkan)"
            )
        ),
        ToolSpec(
            name = "read_notifications",
            description = "Membaca daftar notifikasi terbaru yang terdeteksi oleh AccessibilityService beserta aksi cepatnya.",
            parameters = emptyMap()
        ),
        ToolSpec(
            name = "summarize_notifications",
            description = "Meringkas notifikasi masuk terbaru menggunakan Gemini AI dan menampilkan opsi aksi cepat (Reply/Archive).",
            parameters = mapOf("target" to "Nama aplikasi/pengirim opsional (kosongkan untuk semua notifikasi terbaru)")
        ),
        ToolSpec(
            name = "notification_action",
            description = "Menjalankan aksi cepat pada notifikasi (Reply/Balas, Archive/Arsipkan, Mark as Read, Delete, Dismiss, Open).",
            parameters = mapOf(
                "action" to "reply | archive | mark_read | delete | dismiss | open",
                "reply_text" to "Kalimat balasan jika action = reply",
                "target" to "Nama aplikasi, pengirim, atau id notifikasi (opsional, default notifikasi terbaru)"
            )
        ),
        ToolSpec(
            name = "save_memory",
            description = "Menyimpan atau memperbarui fakta, preferensi pengguna, kontak, kebiasaan, atau referensi tugas ke Notebook lokal agar terus diingat.",
            parameters = mapOf(
                "title" to "Judul topik singkat & konsisten (mis. Preferensi Musik, Login Shopee)",
                "content" to "Isi fakta atau referensi yang dipelajari (DILARANG menulis sandi/PIN mentah)",
                "category" to "Preferensi | Referensi | Kebiasaan | Kontak | Alur Tugas | Fakta",
                "pinned" to "true jika penting dan harus selalu diingat (opsional)"
            ),
            isPrivateLocalOnly = true
        ),
        ToolSpec(
            name = "search_memory",
            description = "Mencari catatan memori atau referensi lokal di Notebook berdasarkan kata kunci atau kategori.",
            parameters = mapOf("query" to "Kata kunci pencarian"),
            isPrivateLocalOnly = true
        ),
        ToolSpec(
            name = "save_skill",
            description = "Menyimpan alur langkah tugas yang berhasil sebagai Skill otomasi yang bisa dipanggil ulang kapan saja.",
            parameters = mapOf(
                "name" to "Nama singkat skill (mis. Putar Lagu Santai Pagi)",
                "trigger_phrase" to "Kalimat pemicu pengguna",
                "target_package" to "Nama aplikasi atau package target (opsional, mis. com.whatsapp)",
                "steps_summary" to "Ringkasan langkah berurutan (DILARANG memuat sandi/PIN)"
            ),
            isPrivateLocalOnly = true
        ),
        ToolSpec(
            name = "run_skill",
            description = "Membaca detail blueprint langkah dari Skill tersimpan (sekaligus membuka aplikasi targetnya bila tersedia) untuk langsung dieksekusi.",
            parameters = mapOf("name" to "Nama atau ID skill"),
            isPrivateLocalOnly = true
        ),
        ToolSpec(
            name = "schedule_task",
            description = "Menjadwalkan pengingat atau tugas latar belakang (Heartbeat).",
            parameters = mapOf("title" to "Judul tugas", "instruction" to "Instruksi tugas"),
            isPrivateLocalOnly = true
        ),
        ToolSpec(
            name = "headset_mode",
            description = "Mengaktifkan, menonaktifkan, atau memeriksa status Mode Headset dengan Active Sensing Bluetooth dan remapping tombol headset.",
            parameters = mapOf(
                "action" to "enable | disable | toggle | status",
                "active_sensing" to "true | false (opsional untuk mengaktifkan/mematikan active sensing otomatis)"
            )
        ),
        ToolSpec(
            name = "get_time_and_location",
            description = "Membaca waktu & zona waktu saat ini serta menyinkronkan lokasi perangkat secara otomatis melalui GPS jika diaktifkan.",
            parameters = mapOf(
                "postal_code" to "Kode pos opsional (hanya jika pengguna secara spesifik menanyakan wilayah kode pos tertentu)",
                "country_code" to "Kode negara ISO 2 huruf (opsional, default ID)"
            )
        ),
        ToolSpec(
            name = "set_location_postal_code",
            description = "Menyimpan kode pos pengguna ke Referensi Lokasi Sistem (Non-GPS) & Notebook permanen agar tidak perlu bertanya lokasi/kode pos lagi.",
            parameters = mapOf(
                "postal_code" to "Kode pos pengguna (mis. 40115 atau 12950)",
                "country_code" to "Kode negara ISO 2 huruf (opsional, default ID)"
            ),
            isPrivateLocalOnly = true
        ),
        ToolSpec(
            name = "speak",
            description = "Mengucapkan pesan suara ke pengguna lewat TTS.",
            parameters = mapOf("message" to "Kalimat yang diucapkan")
        )
    )

    /**
     * Mirrors kuafuai/andee's ToolSchemas.forHub(): strips private local notebook & vault tools
     * when communicating with external hubs or untrusted triggers.
     */
    fun forExternalHub(): List<ToolSpec> = allTools.filterNot { it.isPrivateLocalOnly }

    fun describeForPrompt(trigger: TurnTrigger, allowExternalOnly: Boolean = false): String {
        val allowed = when {
            allowExternalOnly -> forExternalHub()
            trigger == TurnTrigger.NOTIFICATION_EVENT || trigger == TurnTrigger.HEARTBEAT_TASK ->
                allTools.filterNot { it.name == "fill_secret" || it.name == "save_vault_secret" }
            else -> allTools
        }
        return allowed.joinToString("\n") { spec ->
            val params = if (spec.parameters.isEmpty()) "tanpa argumen"
            else spec.parameters.entries.joinToString(", ") { "${it.key} (${it.value})" }
            "- ${spec.name}: ${spec.description} | args: [$params]"
        }
    }
}
