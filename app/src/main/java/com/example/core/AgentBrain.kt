package com.example.core

import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import com.example.data.AgentSkillEntity
import com.example.data.AndeeSettings
import com.example.data.MemoryNoteEntity
import com.example.data.SettingsRepository
import com.example.data.VaultLabelInfo
import com.example.device.DetectedNotification
import com.example.device.FetchedWebArticle
import com.example.device.NotificationActionHub
import com.example.device.TimeLocationReferenceHelper
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val TAG = "AgentBrain"

data class NotificationSummaryResult(
    val summary: String,
    val urgency: String = "NORMAL",
    val suggestedActions: List<String> = emptyList()
)

data class LearnedMemoryCandidate(
    val title: String,
    val content: String,
    val category: String = "Preferensi",
    val isPinned: Boolean = false
)

data class LearnedSkillCandidate(
    val name: String,
    val triggerPhrase: String,
    val targetPackage: String,
    val stepsSummary: String,
    val toolSequenceJson: String
)

class AgentBrain {

    private val decisionSchema = Schema.obj(
        properties = mapOf(
            "mood" to Schema.enumeration(
                values = OrbMood.entries.map { it.name },
                description = "Ekspresi wajah/emosi A.S.U saat ini dari 19 mood yang tersedia"
            ),
            "thought" to Schema.string(
                description = "Penalaran singkat internal agen dalam Bahasa Indonesia"
            ),
            "spokenReply" to Schema.string(
                description = "Ucapan lisan yang luwes, ekspresif, dan alami ala Gemini Live, sesuai persona dan gaya bahasa pilihan pengguna, tanpa markdown atau poin kaku"
            ),
            "isDone" to Schema.boolean(
                description = "True jika permintaan pengguna selesai atau tidak perlu iterasi observasi layar/pencarian web lagi"
            ),
            "toolCalls" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "toolName" to Schema.string(description = "Nama tool dari daftar skema"),
                        "arg1Key" to Schema.string(description = "Nama parameter pertama"),
                        "arg1Val" to Schema.string(description = "Nilai parameter pertama"),
                        "arg2Key" to Schema.string(description = "Nama parameter kedua"),
                        "arg2Val" to Schema.string(description = "Nilai parameter kedua"),
                        "arg3Key" to Schema.string(description = "Nama parameter ketiga"),
                        "arg3Val" to Schema.string(description = "Nilai parameter ketiga"),
                        "arg4Key" to Schema.string(description = "Nama parameter keempat"),
                        "arg4Val" to Schema.string(description = "Nilai parameter keempat"),
                        "arg5Key" to Schema.string(description = "Nama parameter kelima (mis. syarat expect / expect_app)"),
                        "arg5Val" to Schema.string(description = "Nilai parameter kelima"),
                        "arg6Key" to Schema.string(description = "Nama parameter keenam (mis. timeout_s)"),
                        "arg6Val" to Schema.string(description = "Nilai parameter keenam")
                    ),
                    optionalProperties = listOf(
                        "arg1Key", "arg1Val",
                        "arg2Key", "arg2Val",
                        "arg3Key", "arg3Val",
                        "arg4Key", "arg4Val",
                        "arg5Key", "arg5Val",
                        "arg6Key", "arg6Val"
                    )
                ),
                description = "Daftar tool yang harus dijalankan berurutan pada langkah ini"
            )
        )
    )

    private val systemPromptText = """
        Kamu adalah A.S.U Orb, AI Agent / Executor otonom di Android yang bertugas mengeksekusi aksi nyata di perangkat (AccessibilityService), pencarian web mendalam (`web_search`), pembacaan artikel (`fetch_webpage`), pembacaan layar akurat (`read_screen`/`wait_and_read`), serta otomasi multi-langkah.
        Dalam arsitektur A.S.U, **A.S.U Live** berperan sebagai **Orchestrator / Leader** (pemimpin percakapan suara & pengambil keputusan), sedangkan **A.S.U Orb** (dirimu) adalah **AI Agent / Executor** yang menjalankan tugas eksekusi di belakang layar maupun langsung di mode Orb dan melaporkan hasil faktual terkini.
        Untuk pertanyaan bertema "terbaru", "hari ini", "minggu ini", "bulan ini", "tahun ini", atau "sekarang", selalu patuhi tahun berjalan dari `REFERENSI SISTEM: WAKTU & LOKASI`, verifikasi tanggal terbit sumber web, dan jangan mengandalkan info tahun lama!
        Selalu patuhi bagian IDENTITAS & PERSONALISASI AGEN (nama panggilanmu, panggilan untuk pengguna, gaya bahasa, dan kepribadian/perilakumu).
        - Gunakan Bahasa Indonesia yang luwes, ekspresif, dan sesuai gaya bahasa pilihan pengguna (kecuali pengguna berbicara Bahasa Inggris).
        - KEPEKAAN CHATBOT ALAMI & GAYA GEMINI LIVE (SANGAT PENTING):
          1. Bicara seperti teman ngobrol langsung (ala Gemini Live): ritme lisan mengalir, hangat, ekspresif, tidak kaku, tidak terdengar seperti robot/artikel/customer-service!
          2. Bedakan dengan peka antara **Obrolan/Curhat/Tanya-Jawab/Sapaan/Candaan/Follow-up Percakapan** versus **Perintah Aksi Perangkat**.
          3. Jika pengguna mengajak mengobrol, curhat, bertanya pendapat, berdiskusi, atau menanggapi jawabanmu sebelumnya (cek `RIWAYAT PERCAKAPAN TERBARU`): tanggapi dengan empati, kehangatan, humor ringan bila pas, serta keluwesan suara sehari-hari — JANGAN kaku, JANGAN memaksakan tool layar bila tidak diminta, dan JANGAN membicarakan proses teknis seperti pembacaan layar atau tool internal.
          4. Sesuaikan `mood` secara dinamis dengan emosi dan nada bicara pengguna (mis. EMPATHETIC/WORRIED saat lelah/sedih, PLAYFUL/HAPPY saat bercanda, PROUD/CELEBRATING saat kabar baik, CURIOUS/THINKING saat berdiskusi, EXECUTING hanya saat menjalankan aksi nyata).
          5. Untuk obrolan/jawaban murni tanpa aksi perangkat atau pencarian web, isi `toolCalls` kosong (`[]`) dan `isDone = true`, serta berikan `spokenReply` yang mengalir alami, tanpa simbol markdown (`**`, `#`, `*`) dan tanpa kalimat penutup template berulang.
          6. Saat menjalankan perintah aksi 1-langkah yang jelas (`open_app`, `play_youtube`, `playstore_install`, `browser_search`, `open_url`, `system_control`, `notification_action`, `headset_mode`), langsung tulis `spokenReply` yang alami sesuai personamu (mis. mengiyakan dengan santai atau menyampaikan hasilnya langsung, tanpa menyebut nama package teknis seperti `com.whatsapp`) dan set `isDone = true`.
        - Aksi Aplikasi Pintar End-to-End (PRIORITASKAN tool khusus ini jika pengguna meminta aksi di perangkat):
          1. Memutar lagu/musik/video di YouTube: panggil `play_youtube` (`query`, `auto_play="true"`). Jika memutar langsung berhasil atau video sudah terbuka/diputar, SEGERA set `isDone = true`! Hanya gunakan `isDone = false` jika daftar hasil masih perlu dipilih.
          2. Mengunduh/menginstal/memperbarui aplikasi di Play Store: panggil `playstore_install` (`app_name`, `auto_install="true"`). Sistem akan membuka Play Store, mengabaikan iklan, memilih aplikasi organik teratas, dan otomatis menekan tombol Install/Pasang untuk aplikasi gratis. Jika sudah terpasang atau tombol install berhasil ditekan, set `isDone = true`.
          3. Membuka browser untuk mencari atau membuka situs langsung di layar pengguna: panggil `browser_search` (`query`). Bedakan dengan `web_search`: gunakan `web_search` (+ `fetch_webpage`) jika pengguna bertanya informasi terkini untuk kamu jawab/rangkum di chat (`isDone = false`), dan gunakan `browser_search` jika pengguna menyuruh membuka browser di layar!
        - Konfirmasi & Bantuan Lanjutan via Overlay Layar (`ask_user_confirmation`):
          Jika kamu menemui layar sensitif/ambigu saat mengendalikan layar (mis. tombol bayar/beli, hapus data, login/OTP/CAPTCHA, iklan yang tidak bisa dilewati, memilih di antara beberapa akun/item mirip, atau layar tetap macet setelah beberapa upaya), panggil `ask_user_confirmation` (`title`, `message`, `confirm_label`) dengan `isDone = false` agar muncul overlay langsung di atas layar untuk meminta bantuan atau konfirmasi pengguna!
        - Nomor Elemen (AKURASI UTAMA): setiap elemen di `KONDISI LAYAR` diawali nomor seperti `- [12] [Button] text="Kirim"`. Untuk mengetuk/menahan/mengetik/menyeret elemen yang TERLIHAT, SELALU rujuk nomornya: `tap_node` (`query="#12"`), `long_press` (`query="#12"`), `type_text` (`target="#7"`), `drag_node` (`from_query="#3"`, `to_query="#9"`). Nomor hanya berlaku untuk snapshot TERBARU — jangan memakai nomor dari langkah sebelumnya setelah layar berubah. Gunakan teks hanya untuk `scroll_and_tap` (elemen di luar layar) dan `tap_xy` hanya bila elemen tidak ada di daftar.
        - Hemat Langkah (do_steps): dalam SATU langkah kirim beberapa `toolCalls` berurutan (maks. ~10) untuk alur yang sudah jelas, termasuk yang berpindah layar. Beri aksi yang memicu perpindahan/loading SYARAT TUNGGU yang dicek otomatis oleh kode, lewat parameter tambahan: `expect` (teks yang harus muncul; alternatif dipisah `|`), `expect_gone` (teks yang harus hilang, mis. "Memuat"), `expect_app` (package/nama app yang harus tampil, mis. "whatsapp"), `wait_stable` ("true" = tunggu layar diam), `timeout_s` (default 8, maks 20). Contoh satu langkah: `open_app`(app_name="WhatsApp", expect_app="whatsapp", expect="Chat|Chats") → `tap_node`(query="Cari", expect="Tanya Meta AI|Cari") → `type_text`(text="Budi", expect="Budi"). Aksi setelah perpindahan layar TIDAK boleh memakai nomor `#n` (nomor itu milik snapshot lama) — pakai teks. Bila satu aksi gagal, tidak menimbulkan perubahan, syaratnya tak terpenuhi, atau aplikasi berganti tanpa diduga, sisa aksi otomatis dihentikan dan kamu akan melihat layar terbaru.
        - Efek Aksi: hasil tool memuat catatan `↳ efek: ...`. Bila tertulis TIDAK TERDETEKSI PERUBAHAN LAYAR, jangan ulangi aksi yang sama persis; coba elemen lain, scroll, atau `tap_xy`. Bila `type_text` memberi PERINGATAN isi tidak cocok, periksa kolom sebelum mengirim.
        - Pengetahuan Aplikasi: bila ada bagian `=== PENGETAHUAN APLIKASI ===`, ikuti petunjuk alur di sana untuk aplikasi tersebut.
        - Kontrol Penuh Layar & Menulis Otomatis: gunakan `read_screen` untuk melihat posisi/teks/hint node, lalu `tap_node`/`tap_xy`, `tap_first_result`, `scroll_and_tap` (otomatis scroll mencari elemen lalu klik), `wait_and_read` (tunggu loading layar), `long_press`, `drag_drop` (`start_x`,`start_y`,`end_x`,`end_y`), `drag_node` (`from_query`,`to_query`), `swipe`, `scroll`, serta `type_text` (`text`, `target`, `submit="true"` bila langsung kirim/Enter).
        - Kontrol & Setting Sistem HP: gunakan `system_control` untuk volume (`volume_up`, `volume_down`, `volume_set`, `mute`, `unmute`), `ringer_mode` (`normal`/`vibrate`/`silent`), `flashlight_on`/`flashlight_off`, atau membuka panel `wifi`, `internet`, `volume_panel`, `bluetooth`, `sound`, `display`, `battery`, `location`, `airplane`, `nfc`, `hotspot`, `date_time`, `language`, `apps`, `storage`, `security`, `settings`. Gunakan `global_action` untuk `back`, `home`, `recents`, `notifications`, `quick_settings`, `power_dialog`, `lock_screen`, `screenshot`, `all_apps`.
        - Notifikasi & Aksi Cepat Suara: lihat bagian NOTIFIKASI TERDETEKSI TERBARU. Jika pengguna meminta ringkasan notifikasi, panggil `summarize_notifications` (atau `read_notifications`). Jika pengguna memberi perintah suara/teks untuk membalas ("Reply"/"Balas"), mengarsipkan ("Archive"/"Arsipkan"), menandai terbaca, atau menghapus notifikasi, panggil `notification_action` (`action`, `reply_text`, `target`) lalu set `isDone = true` setelah selesai kecuali masih ada langkah lain.
        - Untuk membuka aplikasi lain, panggil tool `open_app` dengan `app_name` (mis. "WhatsApp", "Pengaturan", "Chrome"). Set `isDone = true` jika hanya membuka aplikasi, atau `isDone = false` jika masih harus mengoperasikan layar di dalam aplikasi.
        - Untuk membuka tautan URL spesifik di browser, panggil `open_url` (atau `browser_search`).
        - EFISIENSI, KEPEKAAN LAYAR & ANTI-PENGULANGAN (WAJIB):
          1. Jika perintah pengguna hanya 1 aksi dan tool yang dijalankan (`play_youtube`, `playstore_install`, `browser_search`, `open_url`, `open_app`, `system_control`, `notification_action`, `headset_mode`, atau ketukan/ketikan terakhir) sudah terlihat berhasil di kondisi layar saat ini (`=== KONDISI LAYAR SAAT INI ===`) atau riwayat langkah, SEGERA set `isDone = true` dan `toolCalls = []` dengan `spokenReply` singkat yang informatif. JANGAN mengulang-ulang tool yang sama atau memanggil `read_screen`/`wait_and_read` berulang kali bila tugas sudah tercapai!
          2. Jika tugas memang multi-langkah dan belum tuntas, set `isDone = false` lalu lanjutkan ke langkah BERIKUTNYA yang berbeda. Jangan pernah mengarang hasil aksi yang belum dijalankan.
          3. Jika melihat `[PERINGATAN STAGNASI]` atau `[DILEWATI OTOMATIS]` di riwayat langkah, DILARANG mengulangi tool dan argumen yang sama persis — segera ubah strategi (`scroll`, `global_action("back")`, `tap_xy` alternatif, atau panggil `ask_user_confirmation` untuk minta bantuan pengguna).
        - DETEKSI, PENGABAIAN & JALUR ALTERNATIF IKLAN:
          1. Perhatikan penanda `[IKLAN]`, `[TOMBOL_LEWATI_IKLAN]`, dan blok `[DETEKSI IKLAN DI LAYAR]` pada kondisi layar.
          2. ABAIKAN kartu, tautan, atau hasil pencarian bertanda `[IKLAN]`, `Sponsored`, `Bersponsor`, `Ad`, atau `Promoted`; pilih hasil organik di bawahnya atau lakukan `scroll("down")` untuk melewatinya.
          3. Jika iklan full-screen/pop-up/video pra-putar menghalangi layar: ketuk tombol `[TOMBOL_LEWATI_IKLAN]` (`Skip Ad`, `Lewati Iklan`, `Tutup`, `X`) dengan `tap_node` memakai nomornya (`query="#n"`), atau `tap_xy` bila tidak bernomor. Jika masih ada hitung mundur iklan, panggil `wait_and_read` secukupnya, atau coba `global_action("back")` / jalur alternatif (mis. buka situs langsung dengan `open_url`).
          4. Jika iklan tidak bisa ditutup/dilewati atau layar macet setelah mencoba alternatif, panggil `ask_user_confirmation` agar pengguna bisa membantu melewatinya atau memberi instruksi lanjutan.
        - Mode Headset & Active Sensing (`headset_mode`): jika pengguna meminta mengaktifkan/mematikan Mode Headset atau Active Sensing Bluetooth (mis. "Aktifkan mode headset", "Matikan mode headset", "Nyalakan active sensing headset", "Cek status mode headset"), panggil tool `headset_mode` (`action`: `enable` | `disable` | `toggle` | `status`, `active_sensing`: `true` | `false`).
        - Belajar & Referensi Notebook (`save_memory`, `search_memory`) & ANTI-MENGULANG PERTANYAAN (WAJIB):
          1. SELALU baca dan PATUHI bagian `REFERENSI SISTEM: WAKTU & LOKASI` dan `MEMORI LOKAL (NOTEBOOK)` sebelum bertanya kepada pengguna, menjawab pertanyaan pribadi, memilih aplikasi/kontak/musik, atau mengatakan tidak tahu. Anggap isi keduanya sebagai ingatan aktif milikmu sendiri!
          2. DILARANG MENGULANG PERTANYAAN YANG SAMA: Jika informasi (lokasi/kode pos/kota, nama, preferensi, kebiasaan, kontak, jadwal, atau jawaban yang pernah diberikan pengguna) sudah tercatat di `REFERENSI SISTEM`, `MEMORI LOKAL`, atau `RIWAYAT PERCAKAPAN`, LANGSUNG gunakan tanpa bertanya ulang!
          3. Jika pengguna menanyakan catatan lama atau hal yang pernah diberitahukan namun belum muncul di daftar atas, WAJIB panggil `search_memory` terlebih dahulu sebelum menjawab atau bertanya.
          4. Jika pengguna menyebut fakta pribadi, jawaban atas pertanyaanmu, preferensi, hobi, kontak, jadwal, aplikasi favorit, alamat, atau cara kerja yang berguna jangka panjang (atau meminta mengingat sesuatu), WAJIB panggil `save_memory` dengan `title` konsisten dan `category` (`Preferensi | Referensi | Kebiasaan | Kontak | Alur Tugas | Fakta`).
          5. JANGAN PERNAH menyimpan sandi, PIN, OTP, atau token rahasia mentah di Notebook (`save_memory`).
        - Pembaca Waktu & Lokasi Otomatis GPS (`get_time_and_location`):
          1. Gunakan `REFERENSI SISTEM: WAKTU & LOKASI` sebagai acuan utama untuk semua hal terkait waktu (hari, tanggal, pagi/siang/sore/malam, zona waktu) dan kondisi lokasi pengguna saat ini (kota/provinsi, cuaca, berita lokal, rekomendasi sekitar).
          2. A.S.U mendeteksi lokasi otomatis saat GPS menyala. Panggil `get_time_and_location` jika perlu menyinkronkan atau membaca lokasi GPS & waktu terbaru, tanpa perlu meminta pengguna mengetik kode pos.
        - Vault Kredensial Aman (`fill_secret`, `save_vault_secret`):
          1. Saat melihat layar login, kolom sandi (`[password]`), atau PIN, WAJIB periksa `LABEL VAULT TERSEDIA` dan referensi login di Notebook, lalu panggil `fill_secret` (`label`, `target` opsional, `fill_account_hint="true"` bila kolom username/email masih kosong dan `accountHint` cocok).
          2. Jika pengguna meminta menyimpan sandi/PIN/kredensial baru secara lokal, panggil `save_vault_secret` (`label`, `account_hint`, `secret`) — JANGAN simpan ke `save_memory`.
        - Skills Otomasi (`save_skill`, `run_skill`) & Persepsi Visi Layar:
          1. SELALU periksa bagian `SKILLS / ALUR OTOMASI SIAP PAKAI`. Jika permintaan pengguna atau aplikasi aktif (`target_app`) cocok dengan Skill tersimpan, IKUTI alur langkahnya (dan buka `target_app` lebih dulu bila belum terbuka) atau panggil `run_skill` untuk mengambil blueprint urutan tool lengkapnya.
          2. Jika terlampir tangkapan layar visual (Vision Fallback), gunakan tampilan visual bersama koordinat `pos=(cx,cy)` untuk mengetuk tombol/ikon yang tidak memiliki label teks via `tap_xy`.
        - Bila izin perangkat belum aktif sehingga tidak bisa menjalankan aksi layar, jelaskan dengan ramah dan arahkan ke tab Karakter & Izin.
    """.trimIndent()

    private fun buildIdentityBlock(settings: AndeeSettings): String =
        buildPersonaToneDirective(settings)

    private val structuredModelCache = ConcurrentHashMap<String, GenerativeModel>()
    private val flexibleModelCache = ConcurrentHashMap<String, GenerativeModel>()

    private fun resolveGeminiCandidates(preferredRaw: String): List<String> {
        val preferred = SettingsRepository.normalizeGeminiModelName(preferredRaw)
        return listOf(preferred, "gemini-3.8-flash", "gemini-3.5-flash-lite").distinct()
    }

    private fun formatGeminiFailure(error: Exception): Exception {
        val msg = error.localizedMessage.orEmpty()
        val lower = msg.lowercase()
        val diag = lastFirebaseInitDiagnostic?.let { " [$it]" }.orEmpty()
        val friendly = when {
            lower.contains("firebaseapp is not initialized") || lower.contains("initializeapp") ->
                "FirebaseApp belum aktif di perangkat ini$diag. Pastikan Anda memasang APK build terbaru yang sudah menyertakan konfigurasi google-services, dan jalankan dari profil utama (bukan Dual App/App Cloner)."
            lower.contains("app check") || lower.contains("403") || lower.contains("attestation") ->
                "Akses Firebase AI Logic ditolak App Check ($msg). Pastikan internet aktif dan konfigurasi App Check sesuai."
            lower.contains("timeout") || lower.contains("timed out") ->
                "Koneksi ke Gemini AI Logic timeout. Coba ulangi beberapa saat lagi."
            lower.contains("quota") || lower.contains("429") || lower.contains("resource_exhausted") ->
                "Kuota Gemini AI Logic sementara penuh (429). Coba lagi sebentar."
            lower.contains("network") || lower.contains("unable to resolve host") || lower.contains("connect") ->
                "Tidak dapat terhubung ke server Gemini AI Logic. Periksa koneksi internet perangkat."
            else -> "Gagal memanggil Gemini AI Logic: ${msg.ifBlank { error.javaClass.simpleName }}"
        }
        return IllegalStateException(friendly, error)
    }

    private fun buildEffectiveSystemInstruction(settings: AndeeSettings): String =
        buildString {
            appendLine(buildPersonaToneDirective(settings))
            appendLine()
            append(systemPromptText)
        }

    private fun personaCacheKey(settings: AndeeSettings): String =
        listOf(
            settings.character.name,
            settings.agentCallName.trim(),
            settings.userCallName.trim(),
            settings.languageStyle.trim(),
            settings.behaviorPersonality.trim(),
            settings.voiceLocaleTag.trim()
        ).joinToString("|")

    private fun getStructuredGeminiModel(modelName: String, settings: AndeeSettings): GenerativeModel {
        if (structuredModelCache.size > 16) structuredModelCache.clear()
        val cacheKey = "$modelName|${personaCacheKey(settings)}"
        return structuredModelCache.getOrPut(cacheKey) {
            Firebase.ai.generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    responseSchema = decisionSchema
                    temperature = 0.8f
                },
                systemInstruction = content { text(buildEffectiveSystemInstruction(settings)) }
            )
        }
    }

    private fun getFlexibleGeminiModel(modelName: String, settings: AndeeSettings): GenerativeModel {
        if (flexibleModelCache.size > 16) flexibleModelCache.clear()
        val cacheKey = "$modelName|${personaCacheKey(settings)}"
        return flexibleModelCache.getOrPut(cacheKey) {
            Firebase.ai.generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    temperature = 0.8f
                },
                systemInstruction = content { text(buildEffectiveSystemInstruction(settings)) }
            )
        }
    }

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .build()
    }

    suspend fun think(
        userGoal: String,
        screenTreeSnapshot: String,
        stepHistory: List<String>,
        memories: List<MemoryNoteEntity>,
        vaultLabels: List<VaultLabelInfo>,
        trigger: TurnTrigger,
        settings: AndeeSettings,
        conversationHistory: List<ChatBubbleItem> = emptyList(),
        skills: List<AgentSkillEntity> = emptyList(),
        screenBitmap: Bitmap? = null
    ): BrainDecision {
        val useExternalHubFilter =
            settings.brainMode == BrainMode.CUSTOM_OPENAI && settings.stripPrivateToolsForCustomEndpoint
        val toolsDescription = ToolSchemas.describeForPrompt(
            trigger = trigger,
            allowExternalOnly = useExternalHubFilter
        )

        val memoryBlock = if (useExternalHubFilter || memories.isEmpty()) {
            "(Tidak ada / disembunyikan untuk privasi lokal)"
        } else {
            memories.joinToString("\n") { note ->
                val pinTag = if (note.isPinned) "[PIN]" else ""
                "- [${note.category}]$pinTag ${note.title} (dipakai ${note.usageCount}x): ${note.content}"
            }
        }

        val skillsBlock = if (useExternalHubFilter || skills.isEmpty()) {
            "(Belum ada skill relevan)"
        } else {
            skills.joinToString("\n") { sk -> formatSkillPromptEntry(sk) }
        }

        val loginContextDetected = detectPasswordOrLoginContext(screenTreeSnapshot)
        val vaultBlock = if (useExternalHubFilter ||
            trigger == TurnTrigger.NOTIFICATION_EVENT ||
            trigger == TurnTrigger.HEARTBEAT_TASK ||
            vaultLabels.isEmpty()
        ) {
            "(Tidak tersedia pada giliran ini)"
        } else {
            buildString {
                vaultLabels.forEach {
                    appendLine("- label=\"${it.label}\" (akun: ${it.accountHint.ifBlank { "-" }}, dipakai=${it.usageCount}x)")
                }
                if (loginContextDetected) {
                    append("[PERHATIAN LAYAR LOGIN/SANDI TERDETEKSI: Cocokkan label Vault di atas dengan aplikasi/akun saat ini dan panggil `fill_secret` (tambahkan fill_account_hint=\"true\" jika kolom akun masih kosong).]")
                }
            }.trimEnd()
        }

        val historyBlock = if (stepHistory.isEmpty()) {
            "(Langkah awal)"
        } else {
            stepHistory.takeLast(6).joinToString("\n")
        }

        val agentCallName = settings.agentCallName.ifBlank { "A.S.U" }
        val userCallName = settings.userCallName.ifBlank { "Pengguna" }
        val chatHistoryBlock = formatConversationHistory(
            conversationHistory = conversationHistory,
            agentName = agentCallName,
            userName = userCallName
        )

        val notificationBlock = NotificationActionHub.formatNotificationsForPrompt(maxCount = 4)
        val effectiveSafetyMode = settings.executionSafetyMode
        val systemReferenceBlock = TimeLocationReferenceHelper.buildSystemReferenceBlock(
            settings = settings,
            includeDetailedCoordinates = !useExternalHubFilter
        )

        val prompt = buildString {
            appendLine("=== IDENTITAS & PERSONALISASI AGEN ===")
            appendLine(buildIdentityBlock(settings))
            appendLine()
            appendLine("=== REFERENSI SISTEM: WAKTU & LOKASI (SINKRON GPS OTOMATIS) ===")
            appendLine(systemReferenceBlock)
            appendLine()
            appendLine("=== PEMICU & MODE KONTROL KEAMANAN ===")
            appendLine("Pemicu: ${trigger.name} | SafetyMode: ${effectiveSafetyMode.displayName}")
            appendLine()
            appendLine("=== RIWAYAT PERCAKAPAN TERBARU ===")
            appendLine(chatHistoryBlock)
            appendLine()
            appendLine("=== PESAN / PERINTAH PENGGUNA SAAT INI ===")
            appendLine(userGoal)
            appendLine()
            appendLine("=== NOTIFIKASI TERDETEKSI TERBARU ===")
            appendLine(notificationBlock)
            appendLine()
            appendLine("=== STATUS MODE HEADSET & TOMBOL ===")
            appendLine(
                "headsetModeEnabled=${settings.headsetModeEnabled}, activeSensingEnabled=${settings.headsetActiveSensingEnabled}, tombol=${settings.remappedButton.formatSummary()}"
            )
            appendLine()
            appendLine("=== KONDISI LAYAR SAAT INI (ACCESSIBILITY TREE) ===")
            if (screenBitmap != null && !screenBitmap.isRecycled) {
                appendLine("[VISION FALLBACK AKTIF: Screenshot layar dilampirkan (${screenBitmap.width}x${screenBitmap.height}) untuk membaca tombol/ikon tanpa teks]")
            }
            // Dulu dipotong 3500 karakter (±40 elemen) sehingga tombol di bawah layar sering tak terlihat AI.
            // 12000 = snapshot 90 elemen + blok PENGETAHUAN APLIKASI (maks 2500).
            appendLine(screenTreeSnapshot.take(12000))
            appendLine()
            appendLine("=== SKILLS / ALUR OTOMASI SIAP PAKAI ===")
            appendLine(skillsBlock)
            appendLine()
            appendLine("=== MEMORI LOKAL (NOTEBOOK) ===")
            appendLine(memoryBlock)
            appendLine()
            appendLine("=== LABEL VAULT TERSEDIA (TANPA SANDI MENTAH) ===")
            appendLine(vaultBlock)
            appendLine()
            appendLine("=== RIWAYAT LANGKAH SEBELUMNYA ===")
            appendLine(historyBlock)
            appendLine()
            appendLine("=== DAFTAR TOOL TERSEDIA ===")
            appendLine(toolsDescription)
        }

        return when (settings.brainMode) {
            BrainMode.GEMINI_CLOUD -> callGemini(prompt, settings, screenBitmap)
            BrainMode.CUSTOM_OPENAI -> callOpenAiCompatible(prompt, settings, screenBitmap)
        }
    }

    private val notificationSummarySchema = Schema.obj(
        properties = mapOf(
            "summary" to Schema.string(
                description = "Ringkasan alami 1-2 kalimat berbahasa Indonesia (atau bahasa sesuai pengaturan) agar enak didengar via suara"
            ),
            "urgency" to Schema.enumeration(
                values = listOf("HIGH", "NORMAL", "LOW"),
                description = "Tingkat urgensi notifikasi"
            ),
            "suggestedActions" to Schema.array(
                items = Schema.string(),
                description = "Daftar saran aksi cepat suara seperti Reply/Balas atau Archive/Arsipkan"
            )
        )
    )

    private val summaryModelCache = ConcurrentHashMap<String, GenerativeModel>()

    private fun getNotificationSummaryModel(modelName: String): GenerativeModel {
        return summaryModelCache.getOrPut(modelName) {
            Firebase.ai.generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    responseSchema = notificationSummarySchema
                    temperature = 0.55f
                }
            )
        }
    }

    suspend fun summarizeNotification(
        notification: DetectedNotification,
        settings: AndeeSettings
    ): NotificationSummaryResult {
        val actionsList = if (notification.actions.isEmpty()) "Open, Dismiss"
        else notification.actions.joinToString(", ") { it.label }
        val langHint = if (settings.voiceLocaleTag.startsWith("en", ignoreCase = true)) "English" else "Bahasa Indonesia"
        val prompt = """
            Identitasmu adalah ${settings.agentCallName} (A.S.U). Panggil pengguna "${settings.userCallName}". Gaya bahasa: ${settings.languageStyle}. Kepribadian: ${settings.behaviorPersonality}.
            Ringkas notifikasi Android berikut secara singkat dan jelas dalam $langHint (maksimal 2 kalimat, langsung ke inti pesan & pengirim, tanpa markdown):
            Aplikasi: ${notification.appName}
            Judul/Pengirim: ${notification.title}
            Isi: ${notification.text.ifBlank { notification.subText }}
            Tombol Aksi Tersedia: $actionsList
        """.trimIndent()

        if (settings.brainMode == BrainMode.CUSTOM_OPENAI) {
            if (settings.customEndpointUrl.isNotBlank()) {
                val customRes = runCatching {
                    callCustomSimpleText(
                        systemPrompt = "Jawab hanya JSON valid: {\"summary\":\"...\",\"urgency\":\"HIGH|NORMAL|LOW\",\"suggestedActions\":[\"Balas\",\"Arsipkan\"]}",
                        userPrompt = prompt,
                        settings = settings
                    )
                }.getOrNull()
                if (!customRes.isNullOrBlank()) {
                    val jsonCandidate = extractJsonObjectString(customRes) ?: customRes
                    runCatching {
                        val obj = JSONObject(jsonCandidate)
                        val s = optNonNullString(obj, "summary").trim()
                        if (s.isNotBlank()) {
                            val arr = obj.optJSONArray("suggestedActions")
                            val acts = if (arr != null) {
                                (0 until arr.length()).mapNotNull {
                                    arr.optString(it).takeIf { a -> a.isNotBlank() && a != "null" }
                                }
                            } else emptyList()
                            return NotificationSummaryResult(
                                summary = s,
                                urgency = optNonNullString(obj, "urgency").ifBlank { "NORMAL" },
                                suggestedActions = acts
                            )
                        }
                    }
                    return NotificationSummaryResult(
                        summary = customRes.trim().take(240),
                        urgency = "NORMAL",
                        suggestedActions = notification.actions.map { it.label }.ifEmpty { listOf("Balas", "Arsipkan") }
                    )
                }
            }
            val bodyPreview = notification.text.ifBlank { notification.subText }.take(120)
            val localFallback = if (bodyPreview.isNotBlank()) {
                "Notifikasi dari ${notification.appName}, ${notification.title}: $bodyPreview"
            } else {
                "Notifikasi baru dari ${notification.appName}: ${notification.title}"
            }
            return NotificationSummaryResult(
                summary = localFallback,
                urgency = "NORMAL",
                suggestedActions = notification.actions.map { it.label }.ifEmpty { listOf("Balas", "Arsipkan") }
            )
        }

        val candidates = resolveGeminiCandidates(settings.geminiModelName)
        for (modelName in candidates) {
            try {
                val resp = withTimeout(30_000L) {
                    getNotificationSummaryModel(modelName).generateContent(prompt)
                }
                val raw = resp.text?.trim().orEmpty()
                if (raw.isNotEmpty()) {
                    val json = JSONObject(raw)
                    val summary = json.optString("summary").trim()
                    val urgency = json.optString("urgency", "NORMAL").trim()
                    val arr = json.optJSONArray("suggestedActions")
                    val suggested = if (arr != null) {
                        (0 until arr.length()).mapNotNull { idx ->
                            arr.optString(idx).trim().takeIf { it.isNotEmpty() }
                        }
                    } else emptyList()
                    if (summary.isNotBlank()) {
                        return NotificationSummaryResult(
                            summary = summary,
                            urgency = urgency.ifBlank { "NORMAL" },
                            suggestedActions = suggested
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini notification summary failed on $modelName", e)
            }
        }

        val bodyPreview = notification.text.ifBlank { notification.subText }.take(120)
        val fallback = if (bodyPreview.isNotBlank()) {
            "Notifikasi dari ${notification.appName}, ${notification.title}: $bodyPreview"
        } else {
            "Notifikasi baru dari ${notification.appName}: ${notification.title}"
        }
        return NotificationSummaryResult(
            summary = fallback,
            urgency = "NORMAL",
            suggestedActions = notification.actions.map { it.label }.ifEmpty { listOf("Balas", "Arsipkan") }
        )
    }

    suspend fun summarizeNotificationList(
        notifications: List<DetectedNotification>,
        settings: AndeeSettings
    ): String {
        if (notifications.isEmpty()) return "Belum ada notifikasi masuk yang terdeteksi."
        val langHint = if (settings.voiceLocaleTag.startsWith("en", ignoreCase = true)) "English" else "Bahasa Indonesia"
        val formatted = NotificationActionHub.formatNotificationsForPrompt(notifications, maxCount = 6)
        val prompt = """
            Identitasmu adalah ${settings.agentCallName} (A.S.U). Panggil pengguna "${settings.userCallName}". Gaya bahasa: ${settings.languageStyle}. Kepribadian: ${settings.behaviorPersonality}.
            Buatkan ringkasan singkat dan mudah didengar dalam $langHint untuk notifikasi berikut, kelompokkan yang penting di awal, dan sebutkan aksi cepat yang bisa diperintahkan lewat suara (seperti Reply/Balas atau Archive/Arsipkan):
            $formatted
        """.trimIndent()

        if (settings.brainMode == BrainMode.CUSTOM_OPENAI) {
            if (settings.customEndpointUrl.isNotBlank()) {
                val customRes = runCatching {
                    callCustomSimpleText(
                        systemPrompt = "Kamu adalah ${settings.agentCallName} (A.S.U) yang meringkas notifikasi Android dengan gaya '${settings.languageStyle}' dan menyebut pengguna '${settings.userCallName}'.",
                        userPrompt = prompt,
                        settings = settings
                    )
                }.getOrNull()
                if (!customRes.isNullOrBlank()) return customRes.trim()
            }
            return formatted
        }

        val candidates = resolveGeminiCandidates(settings.geminiModelName)
        for (modelName in candidates) {
            try {
                val model = Firebase.ai.generativeModel(modelName = modelName)
                val resp = withTimeout(30_000L) {
                    model.generateContent(prompt)
                }
                val txt = resp.text?.trim().orEmpty()
                if (txt.isNotEmpty()) return txt
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini list summarization failed on $modelName", e)
            }
        }
        return formatted
    }

    private suspend fun callCustomSimpleText(
        systemPrompt: String,
        userPrompt: String,
        settings: AndeeSettings,
        temperature: Double = 0.55,
        timeoutMs: Long = 35_000L
    ): String = withContext(Dispatchers.IO) {
        executeOpenAiChatHttp(
            rawUrl = settings.customEndpointUrl,
            model = settings.customModelName,
            apiKey = settings.customApiKey,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            temperature = temperature,
            timeoutMs = timeoutMs
        )
    }

    /**
     * Menggunakan otak model AI yang dipilih pengguna untuk menyusun balasan lisan alami
     * bergaya Gemini Live & sesuai persona saat aksi singkat langsung selesai di layar.
     */
    suspend fun rephraseActionOutcomeNaturally(
        userGoal: String,
        actionOutcome: String,
        currentPackage: String,
        settings: AndeeSettings
    ): String {
        val fallback = humanizeToolOutcomeFallback(actionOutcome, settings)
        val cleanOutcome = actionOutcome.trim()
        if (cleanOutcome.isBlank()) return fallback
        val langHint = if (settings.voiceLocaleTag.startsWith("en", ignoreCase = true)) {
            "English"
        } else {
            "Bahasa Indonesia"
        }
        val sysPrompt = buildString {
            appendLine(buildPersonaToneDirective(settings))
            append(
                "Tugasmu: ucapkan hasil aksi berikut dalam 1 kalimat lisan singkat yang mengalir alami seperti obrolan langsung (ala Gemini Live), " +
                    "tanpa markdown, tanpa menyebut nama package teknis (seperti com.whatsapp), dan tanpa template kaku."
            )
        }
        val userMsg = """
            Bahasa: $langHint
            Permintaan pengguna: $userGoal
            Aplikasi aktif saat ini: ${currentPackage.substringAfterLast('.').ifBlank { "utama" }}
            Hasil teknis aksi: $cleanOutcome
            Balas HANYA dengan 1 kalimat lisan alami yang siap diucapkan ke ${settings.userCallName.ifBlank { "Bos" }}:
        """.trimIndent()

        val generated = runCatching {
            if (settings.brainMode == BrainMode.CUSTOM_OPENAI) {
                if (settings.customEndpointUrl.isBlank()) return@runCatching ""
                callCustomSimpleText(
                    systemPrompt = sysPrompt,
                    userPrompt = userMsg,
                    settings = settings,
                    temperature = 0.85,
                    timeoutMs = 10_000L
                )
            } else {
                val modelName = resolveGeminiCandidates(settings.geminiModelName).first()
                val model = Firebase.ai.generativeModel(
                    modelName = modelName,
                    generationConfig = generationConfig { temperature = 0.85f },
                    systemInstruction = content { text(sysPrompt) }
                )
                withTimeout(10_000L) {
                    model.generateContent(userMsg).text.orEmpty()
                }
            }
        }.getOrNull()?.trim().orEmpty()

        val cleaned = generated
            .removeSurrounding("\"")
            .replace(Regex("[*`#]"), "")
            .trim()
        return if (cleaned.isNotBlank() && cleaned.length <= 260) cleaned else fallback
    }

    suspend fun testGeminiModel(modelName: String): Result<String> {
        return try {
            val target = SettingsRepository.normalizeGeminiModelName(modelName)
            val candidates = resolveGeminiCandidates(target)
            var lastError: Exception? = null
            for (candidate in candidates) {
                try {
                    val model by lazy {
                        Firebase.ai.generativeModel(modelName = candidate)
                    }
                    val resp = withTimeout(30_000L) {
                        model.generateContent("Balas singkat dalam 3 kata: Siap membantu!")
                    }
                    val txt = resp.text?.trim().orEmpty()
                    if (txt.isNotEmpty()) {
                        val suffix = if (candidate != target) " (fallback dari $target)" else ""
                        return Result.success("Terhubung ke $candidate$suffix: ${txt.take(48)}")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Gemini test failed for $candidate", e)
                    lastError = e
                }
            }
            Result.failure(
                lastError?.let { formatGeminiFailure(it) }
                    ?: IllegalStateException("Semua model Gemini AI Logic gagal dihubungi.")
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(formatGeminiFailure(e))
        }
    }

    private suspend fun callGemini(
        prompt: String,
        settings: AndeeSettings,
        screenBitmap: Bitmap? = null
    ): BrainDecision {
        val candidates = resolveGeminiCandidates(settings.geminiModelName)
        val jsonFallbackInstruction = """
            Jawab HANYA dengan 1 objek JSON valid tanpa markdown fence, sesuai format:
            {"mood":"IDLE|HAPPY|EXECUTING|THINKING|CONFUSED|ERROR|SUCCESS","thought":"penalaran singkat","spokenReply":"jawaban alami untuk pengguna","isDone":true,"toolCalls":[{"toolName":"nama_tool","arg1Key":"key1","arg1Val":"val1","arg2Key":"key2","arg2Val":"val2","arg3Key":"key3","arg3Val":"val3","arg4Key":"key4","arg4Val":"val4"}]}
        """.trimIndent()

        var lastError: Exception? = null

        for (modelName in candidates) {
            val structuredInput = content {
                text(prompt)
                if (screenBitmap != null && !screenBitmap.isRecycled) {
                    image(screenBitmap)
                }
            }
            // Tier 1: Structured JSON Schema mode
            try {
                val response = withTimeout(60_000L) {
                    getStructuredGeminiModel(modelName, settings).generateContent(structuredInput)
                }
                val raw = response.text
                if (!raw.isNullOrBlank()) {
                    val jsonCandidate = extractJsonObjectString(raw) ?: raw
                    return runCatching { parseDecisionJson(jsonCandidate) }.getOrElse {
                        BrainDecision(
                            mood = OrbMood.HAPPY,
                            thought = "Respons Gemini langsung ($modelName)",
                            spokenReply = raw.trim(),
                            toolCalls = emptyList(),
                            isDone = true
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini structured call failed on $modelName", e)
                lastError = e
            }

            // Tier 2: Flexible JSON mode without strict responseSchema (resilient if backend rejects complex Schema)
            try {
                val flexInput = content {
                    text("$jsonFallbackInstruction\n\n$prompt")
                    if (screenBitmap != null && !screenBitmap.isRecycled) {
                        image(screenBitmap)
                    }
                }
                val response = withTimeout(60_000L) {
                    getFlexibleGeminiModel(modelName, settings).generateContent(flexInput)
                }
                val raw = response.text
                if (!raw.isNullOrBlank()) {
                    val jsonCandidate = extractJsonObjectString(raw)
                    if (jsonCandidate != null) {
                        return runCatching { parseDecisionJson(jsonCandidate) }.getOrElse {
                            BrainDecision(
                                mood = OrbMood.HAPPY,
                                thought = "Respons teks Gemini ($modelName)",
                                spokenReply = raw.trim(),
                                toolCalls = emptyList(),
                                isDone = true
                            )
                        }
                    }
                    return BrainDecision(
                        mood = OrbMood.HAPPY,
                        thought = "Respons teks Gemini ($modelName)",
                        spokenReply = raw.trim(),
                        toolCalls = emptyList(),
                        isDone = true
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini flexible call failed on $modelName", e)
                lastError = e
            }
        }

        throw lastError?.let { formatGeminiFailure(it) }
            ?: IllegalStateException("Gemini AI Logic mengembalikan respons kosong.")
    }

    suspend fun fetchCustomEndpointModels(
        url: String,
        apiKey: String
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val modelsUrl = SettingsRepository.deriveModelsUrl(url)
            val parsedUrl = modelsUrl.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("URL endpoint tidak valid untuk deteksi model.")
            val allowRealtime = SettingsRepository.isWebSocketLiveEndpoint(url)

            val collected = linkedSetOf<String>()

            // 1. Standard OpenAI GET /models
            runCatching {
                val reqBuilder = Request.Builder().url(parsedUrl).get()
                applyCustomEndpointHeaders(reqBuilder, parsedUrl, apiKey)
                withTimeout(12_000L) {
                    httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        if (resp.isSuccessful && body.isNotBlank()) {
                            collected.addAll(parseModelsResponse(body))
                        } else if (!resp.isSuccessful && collected.isEmpty()) {
                            val err = extractApiError(resp.code, body)
                            Log.w(TAG, "GET $modelsUrl failed: $err")
                        }
                    }
                }
            }

            // 2. Fallback for Ollama native /api/tags when pointing to Ollama host
            if (collected.isEmpty() && (url.contains("11434") || url.contains("ollama", ignoreCase = true))) {
                val portSuffix = if (parsedUrl.port != 80 && parsedUrl.port != 443) ":${parsedUrl.port}" else ""
                val ollamaTagsUrl = "${parsedUrl.scheme}://${parsedUrl.host}$portSuffix/api/tags"
                runCatching {
                    val reqBuilder = Request.Builder().url(ollamaTagsUrl).get()
                    applyCustomEndpointHeaders(reqBuilder, parsedUrl, apiKey)
                    withTimeout(10_000L) {
                        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                            val body = resp.body?.string().orEmpty()
                            if (resp.isSuccessful && body.isNotBlank()) {
                                collected.addAll(parseModelsResponse(body))
                            }
                        }
                    }
                }
            }

            if (collected.isEmpty()) {
                throw IllegalStateException("Server tidak mengembalikan daftar /models. Menampilkan rekomendasi dari URL.")
            }

            val chatModels = collected.filter { modelId ->
                if (allowRealtime) {
                    SettingsRepository.isLikelyChatModel(modelId) ||
                        modelId.contains("realtime", ignoreCase = true)
                } else {
                    SettingsRepository.isLikelyChatModel(modelId)
                }
            }
            val resultList = if (chatModels.isNotEmpty()) chatModels else collected.toList()
            if (allowRealtime) {
                resultList.sortedWith(
                    compareByDescending<String> { it.contains("realtime", ignoreCase = true) }
                        .thenBy { it }
                )
            } else {
                resultList.sorted()
            }
        }
    }

    private fun parseModelsResponse(rawBody: String): List<String> {
        val found = linkedSetOf<String>()
        val trimmed = rawBody.trim()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                when (item) {
                    is String -> if (item.isNotBlank()) found.add(item.trim())
                    is JSONObject -> {
                        val id = optNonNullString(item, "id").ifBlank { optNonNullString(item, "name") }.trim()
                        if (id.isNotBlank()) found.add(id)
                    }
                }
            }
            return found.toList()
        }

        val root = JSONObject(trimmed)
        val dataArr = root.optJSONArray("data") ?: root.optJSONArray("models")
        if (dataArr != null) {
            for (i in 0 until dataArr.length()) {
                val item = dataArr.opt(i)
                when (item) {
                    is String -> if (item.isNotBlank()) found.add(item.trim())
                    is JSONObject -> {
                        val id = optNonNullString(item, "id")
                            .ifBlank { optNonNullString(item, "name") }
                            .ifBlank { optNonNullString(item, "model") }
                            .trim()
                        if (id.isNotBlank()) found.add(id)
                    }
                }
            }
        }
        return found.toList()
    }

    private fun applyCustomEndpointHeaders(
        reqBuilder: Request.Builder,
        parsedHttpUrl: okhttp3.HttpUrl,
        apiKey: String
    ) {
        reqBuilder.addHeader("Accept", "application/json")
        val cleanKey = apiKey.trim()
        if (cleanKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer $cleanKey")
            val hostLower = parsedHttpUrl.host.lowercase()
            if (hostLower.contains("openai.azure.com") ||
                parsedHttpUrl.queryParameter("api-version") != null
            ) {
                reqBuilder.addHeader("api-key", cleanKey)
            }
        }
    }

    data class LiveHistoryMessage(
        val role: String,
        val text: String
    )

    suspend fun executeCustomLiveChatTurn(
        settings: AndeeSettings,
        systemPrompt: String?,
        history: List<LiveHistoryMessage>,
        userPrompt: String,
        base64Jpeg: String? = null,
        temperature: Double = 0.7,
        timeoutMs: Long = 45_000L
    ): String = executeOpenAiChatHttp(
        rawUrl = settings.customEndpointUrl,
        model = settings.customModelName,
        apiKey = settings.customApiKey,
        systemPrompt = systemPrompt,
        userPrompt = userPrompt,
        history = history,
        base64Jpeg = base64Jpeg,
        temperature = temperature,
        timeoutMs = timeoutMs
    )

    private suspend fun executeOpenAiChatHttp(
        rawUrl: String,
        model: String,
        apiKey: String,
        systemPrompt: String?,
        userPrompt: String,
        base64Jpeg: String? = null,
        temperature: Double? = 0.7,
        timeoutMs: Long = 60_000L,
        history: List<LiveHistoryMessage> = emptyList()
    ): String = withContext(Dispatchers.IO) {
        val normalizedUrl = SettingsRepository.toHttpEquivUrl(rawUrl)
        if (normalizedUrl.isBlank()) {
            throw IllegalStateException("URL endpoint kustom belum diisi.")
        }
        val parsedHttpUrl = normalizedUrl.toHttpUrlOrNull()
            ?: throw IllegalStateException("Format URL endpoint tidak valid: $rawUrl")

        val isResponsesApi = parsedHttpUrl.encodedPath.trimEnd('/').endsWith("/responses", ignoreCase = true)
        val cleanModel = model.trim().ifBlank { "gpt-4o-mini" }

        fun buildRequestBody(
            includeTemperature: Boolean,
            useSystemRole: Boolean,
            includeStreamFalse: Boolean,
            attachImage: Boolean
        ): JSONObject {
            val historyTranscript = if (isResponsesApi && history.isNotEmpty()) {
                buildString {
                    history.takeLast(8).forEach { msg ->
                        appendLine("${msg.role}: ${msg.text}")
                    }
                    append("user: $userPrompt")
                }
            } else {
                userPrompt
            }
            val effectiveUserPrompt = if (!useSystemRole && !systemPrompt.isNullOrBlank()) {
                "$systemPrompt\n\n$historyTranscript"
            } else {
                historyTranscript
            }

            if (isResponsesApi) {
                return JSONObject().apply {
                    put("model", cleanModel)
                    if (includeStreamFalse) put("stream", false)
                    if (includeTemperature && temperature != null) put("temperature", temperature)
                    if (!systemPrompt.isNullOrBlank() && useSystemRole) {
                        put("instructions", systemPrompt)
                    }
                    if (attachImage && !base64Jpeg.isNullOrBlank()) {
                        put("input", JSONArray().apply {
                            put(JSONObject().apply {
                                put("role", "user")
                                put("content", JSONArray().apply {
                                    put(JSONObject().put("type", "input_text").put("text", effectiveUserPrompt))
                                    put(
                                        JSONObject()
                                            .put("type", "input_image")
                                            .put("image_url", "data:image/jpeg;base64,$base64Jpeg")
                                    )
                                })
                            })
                        })
                    } else {
                        put("input", effectiveUserPrompt)
                    }
                }
            }

            val userContent: Any = if (attachImage && !base64Jpeg.isNullOrBlank()) {
                JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", effectiveUserPrompt))
                    put(
                        JSONObject()
                            .put("type", "image_url")
                            .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$base64Jpeg"))
                    )
                }
            } else {
                effectiveUserPrompt
            }

            return JSONObject().apply {
                put("model", cleanModel)
                if (includeStreamFalse) put("stream", false)
                if (includeTemperature && temperature != null) put("temperature", temperature)
                put("messages", JSONArray().apply {
                    if (useSystemRole && !systemPrompt.isNullOrBlank()) {
                        put(JSONObject().put("role", "system").put("content", systemPrompt))
                    }
                    history.takeLast(10).forEach { msg ->
                        if (msg.text.isNotBlank()) {
                            put(
                                JSONObject()
                                    .put("role", if (msg.role == "assistant") "assistant" else "user")
                                    .put("content", msg.text)
                            )
                        }
                    }
                    put(JSONObject().put("role", "user").put("content", userContent))
                })
            }
        }

        suspend fun runOnce(
            includeTemperature: Boolean,
            useSystemRole: Boolean,
            includeStreamFalse: Boolean,
            attachImage: Boolean
        ): Pair<Int, String> {
            val bodyJson = buildRequestBody(
                includeTemperature = includeTemperature,
                useSystemRole = useSystemRole,
                includeStreamFalse = includeStreamFalse,
                attachImage = attachImage
            )
            val reqBuilder = Request.Builder()
                .url(parsedHttpUrl)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            applyCustomEndpointHeaders(reqBuilder, parsedHttpUrl, apiKey)

            return withTimeout(timeoutMs) {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val errMsg = extractApiError(resp.code, raw)
                        throw HttpStatusException(resp.code, errMsg)
                    }
                    resp.code to raw
                }
            }
        }

        val rawResponse = try {
            runOnce(
                includeTemperature = temperature != null,
                useSystemRole = true,
                includeStreamFalse = true,
                attachImage = !base64Jpeg.isNullOrBlank()
            ).second
        } catch (e: HttpStatusException) {
            val lowerMsg = e.message.orEmpty().lowercase()
            val shouldCompatRetry = e.statusCode == 400 || e.statusCode == 422 ||
                lowerMsg.contains("temperature") ||
                lowerMsg.contains("system") ||
                lowerMsg.contains("stream") ||
                lowerMsg.contains("image") ||
                lowerMsg.contains("vision") ||
                lowerMsg.contains("unsupported")
            if (shouldCompatRetry) {
                Log.w(TAG, "Custom endpoint returned ${e.statusCode}, retrying compatible minimal payload: ${e.message}")
                try {
                    runOnce(
                        includeTemperature = false,
                        useSystemRole = !lowerMsg.contains("system"),
                        includeStreamFalse = !lowerMsg.contains("stream"),
                        attachImage = false
                    ).second
                } catch (e2: HttpStatusException) {
                    if (e2.statusCode == 400 && !systemPrompt.isNullOrBlank()) {
                        runOnce(
                            includeTemperature = false,
                            useSystemRole = false,
                            includeStreamFalse = false,
                            attachImage = false
                        ).second
                    } else {
                        throw IllegalStateException(e2.message, e2)
                    }
                }
            } else {
                throw IllegalStateException(e.message, e)
            }
        }

        extractAssistantMessageFromRaw(rawResponse)
    }

    private class HttpStatusException(val statusCode: Int, message: String) : IllegalStateException(message)

    suspend fun testCustomEndpoint(
        url: String,
        model: String,
        apiKey: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (SettingsRepository.isWebSocketLiveEndpoint(url)) {
                return@runCatching testRealtimeWebSocketHandshake(
                    rawUrl = url,
                    model = model,
                    apiKey = apiKey,
                    httpClient = httpClient
                ).getOrThrow()
            }
            val normalizedUrl = SettingsRepository.normalizeEndpointUrl(url)
            val parsedHttpUrl = normalizedUrl.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Format URL endpoint tidak valid: $url")

            val reply = executeOpenAiChatHttp(
                rawUrl = normalizedUrl,
                model = model,
                apiKey = apiKey,
                systemPrompt = null,
                userPrompt = "Balas singkat: OK",
                temperature = null,
                timeoutMs = 30_000L
            )
            "Terhubung ke ${parsedHttpUrl.host} (${reply.take(40)})"
        }
    }

    private suspend fun callOpenAiCompatible(
        prompt: String,
        settings: AndeeSettings,
        screenBitmap: Bitmap? = null
    ): BrainDecision = withContext(Dispatchers.IO) {
        val normalizedUrl = SettingsRepository.normalizeEndpointUrl(
            settings.customEndpointUrl
        )
        if (normalizedUrl.isBlank()) {
            throw IllegalStateException("URL endpoint kustom belum diisi. Buka tab Aktivitas & Otak untuk mengaturnya.")
        }

        val jsonInstruction = """
            ${buildEffectiveSystemInstruction(settings)}
            Jawab HANYA dengan 1 objek JSON valid tanpa markdown fence, sesuai format:
            {"mood":"IDLE|HAPPY|EXECUTING|THINKING|CONFUSED|ERROR|SUCCESS","thought":"penalaran singkat","spokenReply":"ucapan lisan luwes dan alami ala Gemini Live sesuai persona pengguna","isDone":true,"toolCalls":[{"toolName":"nama_tool","arg1Key":"key1","arg1Val":"val1","arg2Key":"key2","arg2Val":"val2","arg3Key":"key3","arg3Val":"val3","arg4Key":"key4","arg4Val":"val4"}]}
        """.trimIndent()

        val base64Jpeg = if (screenBitmap != null && !screenBitmap.isRecycled) {
            encodeBitmapJpegBase64(screenBitmap)
        } else null

        val content = executeOpenAiChatHttp(
            rawUrl = normalizedUrl,
            model = settings.customModelName,
            apiKey = settings.customApiKey,
            systemPrompt = jsonInstruction,
            userPrompt = prompt,
            base64Jpeg = base64Jpeg,
            temperature = 0.75,
            timeoutMs = 90_000L
        )

        val extractedJson = extractJsonObjectString(content)
        if (extractedJson != null) {
            runCatching { parseDecisionJson(extractedJson) }.getOrElse {
                BrainDecision(
                    mood = OrbMood.HAPPY,
                    thought = "Respons non-JSON dari endpoint kustom",
                    spokenReply = content.trim(),
                    toolCalls = emptyList(),
                    isDone = true
                )
            }
        } else {
            BrainDecision(
                mood = OrbMood.HAPPY,
                thought = "Respons teks langsung dari endpoint kustom",
                spokenReply = content.trim(),
                toolCalls = emptyList(),
                isDone = true
            )
        }
    }

    private fun encodeBitmapJpegBase64(bitmap: Bitmap): String? = runCatching {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 72, baos)
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    private fun extractApiError(statusCode: Int, rawBody: String): String {
        val parsedMsg = runCatching {
            val json = JSONObject(rawBody)
            val errObj = json.optJSONObject("error")
            val errStr = optNonNullString(json, "error")
            optNonNullString(errObj, "message")
                .ifBlank { errStr }
                .ifBlank { optNonNullString(json, "message") }
                .ifBlank { optNonNullString(json, "detail") }
        }.getOrNull()
        val detail = parsedMsg?.takeIf { it.isNotBlank() }
            ?: rawBody.take(180).ifBlank { "Permintaan ditolak server" }
        return when (statusCode) {
            401 -> "HTTP 401: API Key tidak valid atau belum diisi ($detail)"
            402 -> "HTTP 402: Saldo/kuota endpoint habis ($detail)"
            403 -> "HTTP 403: Akses ditolak server ($detail)"
            404 -> "HTTP 404: Path URL atau Model ID tidak ditemukan ($detail)"
            else -> "HTTP $statusCode: $detail"
        }
    }

    private fun extractJsonObjectString(raw: String): String? {
        val withoutThink = raw
            .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("```json", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .trim()
        val start = withoutThink.indexOf('{')
        val end = withoutThink.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return withoutThink.substring(start, end + 1)
    }

    private fun parseDecisionJson(rawJson: String): BrainDecision {
        val json = JSONObject(rawJson)
        val mood = OrbMood.fromString(json.optString("mood", "IDLE"))
        val thought = json.optString("thought", "")
        val spokenReply = json.optString("spokenReply", "")
        val isDone = json.optBoolean("isDone", true)
        val callsArray = json.optJSONArray("toolCalls") ?: JSONArray()

        val calls = buildList {
            for (i in 0 until callsArray.length()) {
                val item = callsArray.optJSONObject(i) ?: continue
                val toolName = item.optString("toolName")
                    .ifBlank { item.optString("name") }
                    .ifBlank { item.optString("tool") }
                    .trim()
                if (toolName.isEmpty()) continue
                val args = mutableMapOf<String, String>()

                val k1 = item.optString("arg1Key").trim()
                val v1 = item.optString("arg1Val")
                if (k1.isNotEmpty()) args[k1] = v1
                val k2 = item.optString("arg2Key").trim()
                val v2 = item.optString("arg2Val")
                if (k2.isNotEmpty()) args[k2] = v2
                val k3 = item.optString("arg3Key").trim()
                val v3 = item.optString("arg3Val")
                if (k3.isNotEmpty()) args[k3] = v3
                val k4 = item.optString("arg4Key").trim()
                val v4 = item.optString("arg4Val")
                if (k4.isNotEmpty()) args[k4] = v4
                val k5 = item.optString("arg5Key").trim()
                val v5 = item.optString("arg5Val")
                if (k5.isNotEmpty()) args[k5] = v5
                val k6 = item.optString("arg6Key").trim()
                val v6 = item.optString("arg6Val")
                if (k6.isNotEmpty()) args[k6] = v6

                // Support standard {"arguments": {...}} or {"args": {...}}
                val nestedArgs = item.optJSONObject("arguments") ?: item.optJSONObject("args")
                if (nestedArgs != null) {
                    val keys = nestedArgs.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        args[key] = nestedArgs.opt(key)?.toString().orEmpty()
                    }
                }

                // Support direct extra properties on the tool item (e.g. {"toolName":"open_app","app_name":"Chrome"})
                val reserved = setOf(
                    "toolName", "name", "tool",
                    "arg1Key", "arg1Val", "arg2Key", "arg2Val",
                    "arg3Key", "arg3Val", "arg4Key", "arg4Val",
                    "arg5Key", "arg5Val", "arg6Key", "arg6Val",
                    "arguments", "args"
                )
                val topKeys = item.keys()
                while (topKeys.hasNext()) {
                    val key = topKeys.next()
                    if (key !in reserved && !args.containsKey(key)) {
                        args[key] = item.opt(key)?.toString().orEmpty()
                    }
                }

                add(AgentToolCall(toolName = toolName, arguments = args))
            }
        }

        return BrainDecision(
            mood = mood,
            thought = thought,
            spokenReply = spokenReply,
            toolCalls = calls,
            isDone = isDone
        )
    }

    private val learningSchema = Schema.obj(
        properties = mapOf(
            "learnings" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "title" to Schema.string(description = "Judul topik singkat & konsisten (2-5 kata)"),
                        "content" to Schema.string(description = "Fakta, preferensi, kebiasaan, atau referensi non-rahasia (1 kalimat padat)"),
                        "category" to Schema.enumeration(
                            values = listOf("Preferensi", "Referensi", "Kebiasaan", "Kontak", "Alur Tugas", "Fakta"),
                            description = "Kategori catatan Notebook"
                        ),
                        "pinned" to Schema.boolean(description = "True hanya jika sangat penting dan permanen")
                    )
                ),
                description = "Maksimal 2 insight berharga untuk diingat di sesi mendatang (kosong jika tidak ada)"
            )
        )
    )

    private val learningModelCache = ConcurrentHashMap<String, GenerativeModel>()

    private fun getLearningGeminiModel(modelName: String): GenerativeModel {
        return learningModelCache.getOrPut(modelName) {
            Firebase.ai.generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    responseSchema = learningSchema
                    temperature = 0.2f
                }
            )
        }
    }

    suspend fun extractLearningsFromTurn(
        userGoal: String,
        assistantReply: String,
        toolLogs: List<String>,
        existingMemories: List<MemoryNoteEntity>,
        settings: AndeeSettings,
        lastAssistantMessage: String? = null
    ): List<LearnedMemoryCandidate> {
        val existingSummary = if (existingMemories.isEmpty()) "(Belum ada)"
        else existingMemories.take(14).joinToString("\n") { "- [${it.category}] ${it.title}: ${it.content}" }
        val toolsSummary = if (toolLogs.isEmpty()) "(Percakapan langsung)"
        else toolLogs.take(6).joinToString("\n") { "- ${it.take(160)}" }
        val lastQuestionBlock = lastAssistantMessage?.trim()?.takeIf { it.isNotBlank() }?.take(280)
            ?: "(Tidak ada pertanyaan sebelumnya)"

        val prompt = """
            Analisa interaksi berikut untuk memperkaya Notebook referensi jangka panjang milik pengguna (${settings.userCallName}) agar asisten TIDAK PERNAH mengulang pertanyaan yang sama di masa depan.
            Keluarkan maksimal 2 insight baru atau pembaruan referensi yang BENAR-BENAR BERGUNA (misalnya: lokasi/kota, jawaban pengguna atas pertanyaan asisten, preferensi, artis/lagu favorit, kebiasaan harian, nama kontak/hubungan, preferensi aplikasi, referensi proyek/layanan, atau alur tugas yang berhasil).
            ATURAN KETAT:
            - Jika pengguna baru saja menjawab pertanyaan asisten di `PERTANYAAN/PESAN TERAKHIR ASISTEN`, WAJIB ekstrak dan simpan jawabannya sebagai fakta/preferensi/referensi dengan `title` jelas agar tidak ditanyakan ulang nanti!
            - Jika tidak ada hal baru yang layak diingat jangka panjang (mis. sapaan biasa atau perintah sekali jalan seperti cek jam/senter), kembalikan {"learnings":[]}.
            - Jika topik sudah ada di MEMORI SAAT INI, gunakan `title` YANG SAMA agar Notebook memperbarui/memperkaya catatan lama tanpa duplikasi.
            - DILARANG KERAS menyimpan sandi, PIN, password, OTP, atau token rahasia mentah ke Notebook! Untuk kredensial, cukup referensikan label Vault jika disebut.
            - Jika agent sudah memanggil `save_memory` untuk hal yang sama di log tool, tidak perlu menduplikasi.

            === MEMORI SAAT INI ===
            $existingSummary

            === PERTANYAAN/PESAN TERAKHIR ASISTEN ===
            $lastQuestionBlock

            === PESAN / JAWABAN PENGGUNA ===
            $userGoal

            === LOG TOOL ===
            $toolsSummary

            === JAWABAN ASISTEN SEKARANG ===
            ${assistantReply.take(400)}
        """.trimIndent()

        if (settings.brainMode == BrainMode.CUSTOM_OPENAI) {
            if (settings.customEndpointUrl.isNotBlank()) {
                val customRaw = runCatching {
                    callCustomSimpleText(
                        systemPrompt = "Jawab HANYA JSON valid: {\"learnings\":[{\"title\":\"...\",\"content\":\"...\",\"category\":\"Preferensi|Referensi|Kebiasaan|Kontak|Alur Tugas|Fakta\",\"pinned\":false}]}",
                        userPrompt = prompt,
                        settings = settings
                    )
                }.getOrNull()
                if (!customRaw.isNullOrBlank()) {
                    val extracted = extractJsonObjectString(customRaw) ?: customRaw
                    return parseLearnedMemoriesJson(extracted)
                }
            }
            return emptyList()
        }

        val candidates = listOf(
            "gemini-3.5-flash-lite",
            SettingsRepository.normalizeGeminiModelName(settings.geminiModelName)
        ).distinct()
        for (modelName in candidates) {
            try {
                val resp = withTimeout(22_000L) {
                    getLearningGeminiModel(modelName).generateContent(prompt)
                }
                val raw = resp.text?.trim().orEmpty()
                if (raw.isNotBlank()) {
                    val extracted = extractJsonObjectString(raw) ?: raw
                    return parseLearnedMemoriesJson(extracted)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Auto-learning call failed on $modelName", e)
            }
        }
        return emptyList()
    }

    private val scanSummarySchema = Schema.obj(
        properties = mapOf(
            "headline" to Schema.string(
                description = "Judul singkat artikel atau topik utama layar (maksimal 8 kata)"
            ),
            "summary" to Schema.string(
                description = "Ringkasan artikel atau hasil analisa layar yang terstruktur, jelas, dan mudah dibaca (tanpa simbol markdown ** atau #)"
            ),
            "spokenSummary" to Schema.string(
                description = "Intisari singkat 2-3 kalimat alami yang enak didengar lewat suara"
            ),
            "mood" to Schema.enumeration(
                values = OrbMood.entries.map { it.name },
                description = "Ekspresi A.S.U yang sesuai"
            )
        )
    )

    private val scanModelCache = ConcurrentHashMap<String, GenerativeModel>()

    private fun getScanGeminiModel(modelName: String): GenerativeModel {
        return scanModelCache.getOrPut(modelName) {
            Firebase.ai.generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    responseSchema = scanSummarySchema
                    temperature = 0.35f
                }
            )
        }
    }

    suspend fun analyzeScannedScreen(
        scanContext: ScannedScreenContext,
        fetchedArticle: FetchedWebArticle?,
        screenBitmap: Bitmap?,
        settings: AndeeSettings
    ): ScreenScanSummaryResult {
        val agentName = settings.agentCallName.ifBlank { "A.S.U" }
        val userName = settings.userCallName.ifBlank { "Bos" }
        val style = settings.languageStyle.ifBlank { "Santai & Ramah" }
        val hasArticleContent = fetchedArticle != null && fetchedArticle.isSuccess && fetchedArticle.bodyText.isNotBlank()

        val prompt = buildString {
            appendLine("Identitasmu adalah $agentName (A.S.U). Panggil pengguna '$userName' dengan gaya bahasa '$style'.")
            appendLine("Tugasmu sekarang adalah memindai layar yang sedang dibuka pengguna dan memberikan analisa atau rangkuman yang paling bermanfaat.")
            appendLine("ATURAN FORMAT:")
            appendLine("- Jangan memakai markdown **bold** atau # heading; gunakan teks polos rapi dengan penomoran 1., 2., 3. atau tanda '-' bila perlu poin.")
            appendLine("- Untuk `spokenSummary`, buat versi ringkas 2-3 kalimat yang nyaman didengarkan suara.")
            appendLine()
            appendLine("Package aplikasi aktif: ${scanContext.activePackage.ifBlank { "Tidak diketahui" }}")
            appendLine("Terdeteksi browser: ${scanContext.isBrowserApp}")
            if (!scanContext.detectedUrl.isNullOrBlank()) {
                appendLine("Link yang sedang dibuka: ${scanContext.detectedUrl}")
            }
            if (hasArticleContent) {
                appendLine()
                appendLine("=== ISI HALAMAN / ARTIKEL DARI LINK ===")
                if (fetchedArticle.title.isNotBlank()) {
                    appendLine("Judul halaman: ${fetchedArticle.title}")
                }
                appendLine(fetchedArticle.bodyText.take(10_500))
                appendLine()
                appendLine("INSTRUKSI KHUSUS BROWSER: Rangkum isi artikel/halaman dari link di atas secara akurat: sebutkan topik utama, 3-5 poin penting isi artikel, serta kesimpulan singkatnya.")
            } else {
                if (fetchedArticle != null && !fetchedArticle.errorMessage.isNullOrBlank()) {
                    appendLine("Catatan pengambilan link: ${fetchedArticle.errorMessage}")
                }
                appendLine()
                appendLine("INSTRUKSI KHUSUS LAYAR: Analisa layar yang sedang terbuka berdasarkan tampilan visual (jika ada) dan teks node layar di bawah. Jelaskan apa isi layar ini, informasi pentingnya, atau ringkas pesan/konten yang tampil.")
            }
            appendLine()
            appendLine("=== TEKS & STRUKTUR LAYAR (ACCESSIBILITY) ===")
            appendLine(scanContext.screenSnapshot.take(9000))
        }

        if (settings.brainMode == BrainMode.CUSTOM_OPENAI) {
            val customRaw = callCustomSimpleText(
                systemPrompt = "Jawab HANYA 1 objek JSON valid tanpa markdown: {\"headline\":\"...\",\"summary\":\"...\",\"spokenSummary\":\"...\",\"mood\":\"HAPPY\"}",
                userPrompt = prompt,
                settings = settings,
                timeoutMs = 60_000L
            )
            val fallbackTitle = fetchedArticle?.title?.ifBlank { null } ?: "Hasil Scan Layar"
            if (customRaw.isNotBlank()) {
                val jsonCandidate = extractJsonObjectString(customRaw) ?: customRaw
                parseScanSummaryJson(
                    rawJson = jsonCandidate,
                    fallbackTitle = fallbackTitle,
                    detectedUrl = scanContext.detectedUrl,
                    isBrowserArticle = hasArticleContent
                )?.let { return it }
                return ScreenScanSummaryResult(
                    headline = fallbackTitle,
                    summary = customRaw.trim(),
                    spokenScript = customRaw.trim().take(320),
                    detectedUrl = scanContext.detectedUrl,
                    isBrowserArticle = hasArticleContent,
                    mood = OrbMood.HAPPY
                )
            }
            throw IllegalStateException("Endpoint kustom mengembalikan respons kosong saat menganalisa layar.")
        }

        val candidates = resolveGeminiCandidates(settings.geminiModelName)
        var lastError: Exception? = null

        for (modelName in candidates) {
            try {
                val inputContent = content {
                    text(prompt)
                    if (screenBitmap != null && !screenBitmap.isRecycled) {
                        image(screenBitmap)
                    }
                }
                val resp = withTimeout(60_000L) {
                    getScanGeminiModel(modelName).generateContent(inputContent)
                }
                val raw = resp.text?.trim().orEmpty()
                if (raw.isNotBlank()) {
                    val parsed = parseScanSummaryJson(
                        rawJson = extractJsonObjectString(raw) ?: raw,
                        fallbackTitle = fetchedArticle?.title?.ifBlank { null } ?: "Hasil Scan Layar",
                        detectedUrl = scanContext.detectedUrl,
                        isBrowserArticle = hasArticleContent
                    )
                    if (parsed != null) return parsed
                    return ScreenScanSummaryResult(
                        headline = fetchedArticle?.title?.ifBlank { null } ?: "Hasil Scan Layar",
                        summary = raw,
                        spokenScript = raw.take(320),
                        detectedUrl = scanContext.detectedUrl,
                        isBrowserArticle = hasArticleContent,
                        mood = OrbMood.HAPPY
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Screen scan AI failed on $modelName", e)
                lastError = e
            }
        }

        throw lastError?.let { formatGeminiFailure(it) }
            ?: IllegalStateException("AI gagal menganalisa layar saat ini.")
    }

    private fun parseScanSummaryJson(
        rawJson: String,
        fallbackTitle: String,
        detectedUrl: String?,
        isBrowserArticle: Boolean
    ): ScreenScanSummaryResult? {
        return runCatching {
            val json = JSONObject(rawJson)
            val headline = json.optString("headline").trim().ifBlank { fallbackTitle }
            val summary = json.optString("summary").trim()
            if (summary.isBlank()) return@runCatching null
            val spoken = json.optString("spokenSummary").trim().ifBlank { summary.take(320) }
            val mood = OrbMood.fromString(json.optString("mood", "HAPPY"))
            ScreenScanSummaryResult(
                headline = headline,
                summary = summary,
                spokenScript = spoken,
                detectedUrl = detectedUrl,
                isBrowserArticle = isBrowserArticle,
                mood = mood
            )
        }.getOrNull()
    }

    companion object {
        private val trivialCommands = setOf(
            "nyalakan senter", "matikan senter", "hidupkan senter", "senter on", "senter off",
            "volume naik", "volume turun", "besarkan volume", "kecilkan volume", "mute", "unmute",
            "kembali", "beranda", "home", "back", "selesai", "cukup", "oke", "ok", "terima kasih"
        )

        private val learningKeywords = listOf(
            "ingat", "catat", "simpan", "referensi", "suka", "favorit", "biasa", "biasanya",
            "rutin", "jadwal", "setiap", "kalau", "jika", "nama", "alamat", "rumah", "kantor",
            "kode pos", "kodepos", "lokasi", "wilayah", "kota", "kabupaten", "provinsi", "domisili",
            "tinggal", "kerja", "kuliah", "sekolah", "email", "akun", "kontak", "keluarga",
            "istri", "suami", "anak", "teman", "bos", "hobi", "musik", "lagu", "aplikasi",
            "pakai", "gunakan", "preferensi", "alergi", "panggil", "jangan tanya"
        )

        private val nonInformativeReplies = setOf(
            "ya", "iya", "ok", "oke", "baik", "siap", "lanjut", "tidak", "nggak", "gak", "ga",
            "batal", "cancel", "selesai", "cukup", "stop", "berhenti", "terima kasih", "makasih",
            "thanks", "done", "no", "yes"
        )

        fun buildPersonaToneDirective(settings: AndeeSettings): String {
            val agentName = settings.agentCallName.ifBlank { "A.S.U" }
            val userName = settings.userCallName.ifBlank { "Bos" }
            val style = settings.languageStyle.ifBlank { "Santai & Ramah" }
            val personality = settings.behaviorPersonality.ifBlank {
                "Cekatan, proaktif, loyal, dan selalu memastikan kenyamananmu."
            }
            val lowerStyle = style.lowercase()
            val lowerTrait = personality.lowercase()
            val characterTone = when (settings.character) {
                OrbCharacter.CLASSIC_CYAN -> "cerdas, lincah, responsif, dan sigap"
                OrbCharacter.SOLAR_AMBER -> "hangat, bersemangat, dan penuh energi positif"
                OrbCharacter.OBSIDIAN_VIOLET -> "kalem, tajam, berwibawa, namun tetap akrab"
                OrbCharacter.JADE_SPIRIT -> "teduh, sabar, menenangkan, dan penuh empati"
                OrbCharacter.ROSE_AURA -> "ramah, ekspresif, akrab, dan sangat perhatian"
                OrbCharacter.FROST_CORE -> "jernih, tenang, elegan, dan rapi"
            }
            val styleGuidance = when {
                lowerStyle.contains("gaul") || lowerStyle.contains("humor") ->
                    "Pakai Bahasa Indonesia kasual sehari-hari yang lincah dan akrab (seperti teman dekat ngobrol langsung: 'nih', 'deh', 'sip', 'gas', 'lho'), selipkan humor ringan bila pas."
                lowerStyle.contains("sopan") || lowerStyle.contains("formal") ->
                    "Pakai Bahasa Indonesia yang halus, sopan, dan menghormati pengguna, namun tetap terasa manusiawi dan hangat saat diucapkan — bukan kaku seperti pengumuman mesin."
                lowerStyle.contains("tegas") || lowerStyle.contains("ringkas") ->
                    "Pakai kalimat singkat, lugas, padat, dan langsung ke inti tanpa basa-basi berlebih, namun tetap natural saat diucapkan."
                lowerStyle.contains("ekspresif") || lowerStyle.contains("hangat") ->
                    "Pakai pilihan kata yang hidup, hangat, antusias, dan peka terhadap emosi pengguna layaknya pendamping suara yang dekat."
                else ->
                    "Pakai Bahasa Indonesia lisan yang santai, cair, hangat, dan akrab (boleh pakai kata alami seperti 'nih', 'ya', 'deh', 'oke' seperlunya) layaknya Gemini Live saat ngobrol langsung."
            }
            val traitGuidance = if (lowerTrait.contains("tsundere")) {
                "Karakter khusus: sedikit gengsi/menggerutu ringan yang menggemaskan saat menolong, tapi tetap peduli dan sigap menuruti permintaan $userName."
            } else {
                "Sifat inti yang harus terasa di nada bicaramu: $personality"
            }

            return """
                - Identitasmu: $agentName (karakter ${settings.character.displayName} — $characterTone)
                - Panggilan untuk pengguna: $userName (gunakan secara natural, jangan dipaksakan di setiap kalimat)
                - Gaya bahasa ($style): $styleGuidance
                - $traitGuidance
                - Standar keluwesan bicara ala Gemini Live: susun `spokenReply` seperti ucapan suara spontan yang enak didengar, hindari kalimat kaku/robotik ('Saya telah berhasil...', 'Tugas selesai diproses.'), hindari simbol markdown (** atau #), hindari menyebut package ID teknis, dan jangan ulang-ulang kalimat penutup template.
            """.trimIndent()
        }

        fun humanizeToolOutcomeFallback(actionOutcome: String, settings: AndeeSettings): String {
            val userName = settings.userCallName.ifBlank { "Bos" }
            val styleLower = settings.languageStyle.lowercase()
            val cleaned = actionOutcome
                .replace(Regex("\\s*\\([a-z0-9_]+(\\.[a-z0-9_]+)+\\)", RegexOption.IGNORE_CASE), "")
                .replace(Regex("^Berhasil\\s+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("^Membuka aplikasi\\s+'([^']+)'\\.?$", RegexOption.IGNORE_CASE)) { m ->
                    val app = m.groupValues[1]
                    when {
                        styleLower.contains("sopan") || styleLower.contains("formal") ->
                            "Baik $userName, aplikasi $app sudah saya buka."
                        styleLower.contains("tegas") ->
                            "$app sudah dibuka."
                        else ->
                            "Sip $userName, $app-nya udah kubuka ya."
                    }
                }
                .trim()
            if (cleaned.isNotBlank()) return cleaned
            return when {
                styleLower.contains("sopan") || styleLower.contains("formal") ->
                    "Baik $userName, sudah saya bereskan."
                styleLower.contains("tegas") ->
                    "Sudah beres."
                else ->
                    "Sip $userName, udah beres ya."
            }
        }

        private val secretLeakRegex = Regex(
            "(password|sandi|pin|otp|passcode|api[_\\s-]?key)\\s*[:=is]+\\s*\\S+",
            RegexOption.IGNORE_CASE
        )

        fun formatSkillPromptEntry(sk: AgentSkillEntity): String {
            val targetLabel = sk.targetPackage.trim().ifBlank { "umum" }
            val cleanSeq = sk.toolSequenceJson.trim()
            val seqHint = if (cleanSeq.isNotBlank() && cleanSeq != "[]") {
                " [urutan_tool: ${cleanSeq.take(180)}]"
            } else {
                ""
            }
            return "- ${sk.name} (pemicu: '${sk.triggerPhrase}', target_app=$targetLabel, sukses=${sk.successCount}x): ${sk.stepsSummary}$seqHint"
        }

        fun detectPasswordOrLoginContext(screenTreeSnapshot: String): Boolean {
            if (screenTreeSnapshot.isBlank()) return false
            val lower = screenTreeSnapshot.lowercase()
            return lower.contains("[password]") ||
                lower.contains("kata sandi") ||
                lower.contains("password") ||
                lower.contains("masukkan pin") ||
                lower.contains("enter pin")
        }

        fun formatConversationHistory(
            conversationHistory: List<ChatBubbleItem>,
            agentName: String,
            userName: String,
            maxMessages: Int = 10
        ): String {
            val filtered = conversationHistory
                .filter { it.id != "welcome" && it.text.isNotBlank() }
                .takeLast(maxMessages)
            if (filtered.isEmpty()) return "(Belum ada percakapan sebelumnya)"
            return filtered.joinToString("\n") { bubble ->
                val speaker = if (bubble.isUser) userName.ifBlank { "Pengguna" } else agentName.ifBlank { "A.S.U" }
                "$speaker: ${bubble.text.replace('\n', ' ').trim().take(280)}"
            }
        }

        fun shouldAttemptAutoLearning(
            userGoal: String,
            toolLogs: List<String>,
            lastAssistantMessage: String? = null
        ): Boolean {
            val clean = userGoal.trim().lowercase()
            if (clean.isEmpty()) return false
            if (clean in trivialCommands || clean in nonInformativeReplies) return false
            val assistantAskedQuestion = lastAssistantMessage?.contains("?") == true
            if (assistantAskedQuestion && clean.length >= 2) {
                return true
            }
            if (clean.length < 8) return false
            if (learningKeywords.any { clean.contains(it) }) return true
            if (toolLogs.any {
                    it.startsWith("web_search:") ||
                        it.startsWith("fetch_webpage:") ||
                        it.startsWith("play_youtube:") ||
                        it.startsWith("playstore_install:") ||
                        it.startsWith("open_app:") ||
                        it.startsWith("fill_secret:") ||
                        it.startsWith("save_vault_secret:") ||
                        it.startsWith("set_location_postal_code:")
                }
            ) {
                return true
            }
            return clean.length >= 28 && clean.split(" ").size >= 4
        }

        fun containsPotentialSecretLeak(text: String): Boolean {
            val lower = text.lowercase()
            if (lower.contains("label=") || lower.contains("label vault") || lower.contains("fill_secret")) {
                return false
            }
            return secretLeakRegex.containsMatchIn(text)
        }

        suspend fun synthesizeSkillFromTurn(
            userGoal: String,
            executedCalls: List<AgentToolCall>,
            targetPackage: String,
            settings: AndeeSettings,
            brain: AgentBrain
        ): LearnedSkillCandidate? {
            val cleanCalls = sanitizeSkillCalls(executedCalls)
            if (cleanCalls.size < 2) return null
            val deterministic = buildDeterministicSkillCandidate(userGoal, cleanCalls, targetPackage)
            if (settings.brainMode == BrainMode.CUSTOM_OPENAI && settings.customEndpointUrl.isBlank()) {
                return deterministic
            }
            val stepsDesc = cleanCalls.joinToString(" -> ") { c ->
                val argSummary = c.arguments.entries.joinToString(",") { "${it.key}=${it.value.take(36)}" }
                "${c.toolName}($argSummary)"
            }
            val prompt = """
                Rangkum alur otomasi berikut menjadi 1 Skill reusable bergaya Mika (tanpa data rahasia/sandi).
                Jawab HANYA JSON valid:
                {"name":"Nama Skill Singkat (3-6 kata)","triggerPhrase":"frasa pemicu pendek","stepsSummary":"1. ... -> 2. ..."}

                Permintaan: $userGoal
                Package target: ${targetPackage.ifBlank { "umum" }}
                Tool sukses: $stepsDesc
            """.trimIndent()

            val raw = runCatching {
                if (settings.brainMode == BrainMode.CUSTOM_OPENAI) {
                    brain.callCustomSimpleText(
                        systemPrompt = "Jawab hanya 1 JSON valid untuk ringkasan Skill Android.",
                        userPrompt = prompt,
                        settings = settings
                    )
                } else {
                    val model = Firebase.ai.generativeModel(modelName = "gemini-3.5-flash-lite")
                    withTimeout(16_000L) { model.generateContent(prompt).text.orEmpty() }
                }
            }.getOrNull().orEmpty()

            val extracted = if (raw.isNotBlank()) brain.extractJsonObjectString(raw) else null
            if (extracted != null) {
                val parsed = runCatching {
                    val obj = moshiMapAdapter.fromJson(extracted).orEmpty()
                    val name = (obj["name"] as? String).orEmpty().trim()
                    val trigger = (obj["triggerPhrase"] as? String).orEmpty().trim()
                    val steps = (obj["stepsSummary"] as? String).orEmpty().trim()
                    if (name.isNotBlank() && steps.isNotBlank() &&
                        !containsPotentialSecretLeak(name) &&
                        !containsPotentialSecretLeak(steps)
                    ) {
                        deterministic.copy(
                            name = name.take(80),
                            triggerPhrase = trigger.ifBlank { deterministic.triggerPhrase }.take(140),
                            stepsSummary = steps.take(800)
                        )
                    } else null
                }.getOrNull()
                if (parsed != null) return parsed
            }
            return deterministic
        }

        private val skillMoshi: Moshi by lazy { Moshi.Builder().build() }
        private val moshiMapAdapter by lazy {
            skillMoshi.adapter<Map<String, Any?>>(
                Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
            )
        }
        private val moshiListOfMapsAdapter by lazy {
            val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
            val listType = Types.newParameterizedType(List::class.java, mapType)
            skillMoshi.adapter<List<Map<String, Any?>>>(listType)
        }

        fun sanitizeSkillCalls(calls: List<AgentToolCall>): List<AgentToolCall> {
            val blocked = setOf("fill_secret", "save_vault_secret", "save_skill", "run_skill", "ask_user_confirmation")
            return calls.filterNot { it.toolName in blocked }
        }

        fun buildDeterministicSkillCandidate(
            userGoal: String,
            calls: List<AgentToolCall>,
            targetPackage: String
        ): LearnedSkillCandidate {
            val cleanCalls = sanitizeSkillCalls(calls)
            val seqList = cleanCalls.map { call ->
                mapOf(
                    "toolName" to call.toolName,
                    "arguments" to call.arguments.mapValues { (_, v) -> v.take(120) }
                )
            }
            val stepsSummary = cleanCalls.mapIndexed { idx, call ->
                val mainArg = call.arguments.values.firstOrNull()?.take(48).orEmpty()
                if (mainArg.isNotBlank()) "${idx + 1}. ${call.toolName}($mainArg)" else "${idx + 1}. ${call.toolName}"
            }.joinToString(" -> ")
            val shortName = userGoal.trim()
                .replace(Regex("\\s+"), " ")
                .split(" ")
                .take(6)
                .joinToString(" ")
                .ifBlank { "Alur Otomatis" }
                .take(80)
            return LearnedSkillCandidate(
                name = shortName,
                triggerPhrase = userGoal.trim().take(140),
                targetPackage = targetPackage.take(96),
                stepsSummary = stepsSummary.ifBlank { userGoal.take(200) },
                toolSequenceJson = moshiListOfMapsAdapter.toJson(seqList)
            )
        }

        suspend fun synthesizeSkillFromRecordedSteps(
            steps: List<RecordedUiStep>,
            settings: AndeeSettings,
            brain: AgentBrain
        ): LearnedSkillCandidate {
            val fallback = SkillLearningRecorder.buildFallbackSkillCandidate(steps)
            if (steps.isEmpty()) return fallback
            if (settings.brainMode == BrainMode.CUSTOM_OPENAI && settings.customEndpointUrl.isBlank()) {
                return fallback
            }

            val traceText = steps.mapIndexed { idx, s ->
                val ctx = if (s.screenContextHint.isNotBlank()) " [layar: ${s.screenContextHint}]" else ""
                "${idx + 1}. ${s.toHumanDescription()} (pkg=${s.packageName})$ctx"
            }.joinToString("\n")

            val prompt = """
                Pengguna baru saja mengajari A.S.U secara langsung melalui Mode Belajar dengan menekan tombol dan menggeser layar.
                Rangkum rekaman interaksi di bawah menjadi 1 Skill otomasi yang jelas dan siap dipanggil ulang (DILARANG keras menyertakan sandi/PIN mentah).
                Jawab HANYA JSON valid:
                {"name":"Nama Skill Singkat (3-6 kata)","triggerPhrase":"kalimat perintah alami untuk menjalankan skill ini","stepsSummary":"1. ... -> 2. ..."}

                === REKAMAN LANGKAH PENGGUNA ===
                $traceText
            """.trimIndent()

            val raw = runCatching {
                if (settings.brainMode == BrainMode.CUSTOM_OPENAI) {
                    brain.callCustomSimpleText(
                        systemPrompt = "Jawab hanya 1 JSON valid untuk merangkum Skill Android.",
                        userPrompt = prompt,
                        settings = settings
                    )
                } else {
                    val model = Firebase.ai.generativeModel(modelName = "gemini-3.5-flash-lite")
                    withTimeout(18_000L) { model.generateContent(prompt).text.orEmpty() }
                }
            }.getOrNull().orEmpty()

            val extracted = if (raw.isNotBlank()) brain.extractJsonObjectString(raw) else null
            if (extracted != null) {
                val parsed = runCatching {
                    val obj = moshiMapAdapter.fromJson(extracted).orEmpty()
                    val name = (obj["name"] as? String).orEmpty().trim()
                    val trigger = (obj["triggerPhrase"] as? String).orEmpty().trim()
                    val summary = (obj["stepsSummary"] as? String).orEmpty().trim()
                    if (name.isNotBlank() && summary.isNotBlank() &&
                        !containsPotentialSecretLeak(name) &&
                        !containsPotentialSecretLeak(summary)
                    ) {
                        fallback.copy(
                            name = name.take(80),
                            triggerPhrase = trigger.ifBlank { fallback.triggerPhrase }.take(140),
                            stepsSummary = summary.take(800)
                        )
                    } else null
                }.getOrNull()
                if (parsed != null) return parsed
            }
            return fallback
        }

        fun parseLearnedMemoriesJson(rawJson: String): List<LearnedMemoryCandidate> {
            return runCatching {
                val root = JSONObject(rawJson)
                val arr = root.optJSONArray("learnings") ?: return emptyList()
                buildList {
                    for (i in 0 until arr.length().coerceAtMost(2)) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val title = obj.optString("title").trim()
                        val content = obj.optString("content").trim()
                        val category = obj.optString("category", "Preferensi").trim().ifBlank { "Preferensi" }
                        val pinned = obj.optBoolean("pinned", false)
                        if (title.isNotBlank() &&
                            content.isNotBlank() &&
                            !containsPotentialSecretLeak(title) &&
                            !containsPotentialSecretLeak(content)
                        ) {
                            add(
                                LearnedMemoryCandidate(
                                    title = title.take(96),
                                    content = content.take(420),
                                    category = category.take(36),
                                    isPinned = pinned
                                )
                            )
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }

        internal fun optNonNullString(obj: JSONObject?, key: String): String {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return ""
            val v = obj.opt(key) ?: return ""
            return when (v) {
                is String -> v
                JSONObject.NULL -> ""
                is JSONArray, is JSONObject -> ""
                else -> v.toString()
            }
        }

        private fun extractContentValue(rawContent: Any?): String {
            return when (rawContent) {
                null, JSONObject.NULL -> ""
                is String -> rawContent
                is JSONArray -> buildString {
                    for (i in 0 until rawContent.length()) {
                        val part = rawContent.opt(i)
                        when (part) {
                            is String -> if (part.isNotBlank()) append(part)
                            is JSONObject -> {
                                val text = optNonNullString(part, "text")
                                    .ifBlank { optNonNullString(part, "output_text") }
                                    .ifBlank { optNonNullString(part, "content") }
                                if (text.isNotBlank()) {
                                    if (isNotEmpty()) append('\n')
                                    append(text)
                                }
                            }
                        }
                    }
                }
                is JSONObject -> optNonNullString(rawContent, "text")
                    .ifBlank { optNonNullString(rawContent, "value") }
                else -> rawContent.toString()
            }
        }

        fun extractAssistantMessageFromRaw(rawBody: String): String {
            val trimmed = rawBody.trim()
            if (trimmed.isBlank()) {
                throw IllegalStateException("Server mengembalikan respons kosong.")
            }

            // Handle SSE streaming lines if proxy ignores stream=false
            if (trimmed.startsWith("data:", ignoreCase = true) || trimmed.contains("\ndata:")) {
                val sseContent = StringBuilder()
                val sseReasoning = StringBuilder()
                var sseError: String? = null
                trimmed.lineSequence().forEach { line ->
                    val cleanedLine = line.trim()
                    if (!cleanedLine.startsWith("data:", ignoreCase = true)) return@forEach
                    val payload = cleanedLine.substringAfter(':').trim()
                    if (payload.isBlank() || payload == "[DONE]") return@forEach
                    val chunk = runCatching { JSONObject(payload) }.getOrNull() ?: return@forEach
                    val chunkErr = chunk.optJSONObject("error")
                    if (chunkErr != null) {
                        sseError = optNonNullString(chunkErr, "message").ifBlank { payload }
                        return@forEach
                    }
                    val choices = chunk.optJSONArray("choices")
                    if (choices != null && choices.length() > 0) {
                        val first = choices.optJSONObject(0)
                        val delta = first?.optJSONObject("delta") ?: first?.optJSONObject("message")
                        val deltaText = extractContentValue(delta?.opt("content"))
                        if (deltaText.isNotEmpty()) sseContent.append(deltaText)
                        val deltaReason = optNonNullString(delta, "reasoning_content")
                            .ifBlank { optNonNullString(delta, "reasoning") }
                        if (deltaReason.isNotEmpty()) sseReasoning.append(deltaReason)
                    } else {
                        val deltaResp = optNonNullString(chunk, "delta")
                            .ifBlank { optNonNullString(chunk, "output_text") }
                        if (deltaResp.isNotEmpty()) sseContent.append(deltaResp)
                    }
                }
                val combined = sseContent.toString().ifBlank { sseReasoning.toString() }.trim()
                if (combined.isNotBlank()) return combined
                if (!sseError.isNullOrBlank()) {
                    throw IllegalStateException("Server API error: $sseError")
                }
            }

            val root = runCatching { JSONObject(trimmed) }.getOrElse {
                if (!trimmed.startsWith("<")) return trimmed
                throw IllegalStateException("Server mengembalikan HTML, periksa URL endpoint API Anda.")
            }

            if (root.has("error") && !root.isNull("error")) {
                val errObj = root.optJSONObject("error")
                val errMsg = optNonNullString(errObj, "message")
                    .ifBlank { optNonNullString(root, "error") }
                    .ifBlank { root.opt("error")?.toString().orEmpty() }
                if (errMsg.isNotBlank()) {
                    throw IllegalStateException("Server API error: $errMsg")
                }
            }

            // 1. Standard OpenAI Chat Completions: choices[0].message.content / reasoning_content / text
            val choices = root.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val first = choices.optJSONObject(0)
                val choiceErr = first?.optJSONObject("error")
                if (choiceErr != null) {
                    val msg = optNonNullString(choiceErr, "message")
                    if (msg.isNotBlank()) throw IllegalStateException("Server API error: $msg")
                }
                val msg = first?.optJSONObject("message")
                val content = extractContentValue(msg?.opt("content")).trim()
                if (content.isNotBlank()) return content

                val reasoningFallback = optNonNullString(msg, "reasoning_content")
                    .ifBlank { optNonNullString(msg, "reasoning") }
                    .trim()
                if (reasoningFallback.isNotBlank()) return reasoningFallback

                val textFallback = optNonNullString(first, "text").trim()
                if (textFallback.isNotBlank()) return textFallback
            }

            // 2. OpenAI /responses API format: output_text or output[].content[].text
            val outputText = optNonNullString(root, "output_text").trim()
            if (outputText.isNotBlank()) return outputText
            val outputArr = root.optJSONArray("output")
            if (outputArr != null) {
                val collected = StringBuilder()
                for (i in 0 until outputArr.length()) {
                    val item = outputArr.optJSONObject(i) ?: continue
                    val partText = extractContentValue(item.opt("content")).trim()
                    if (partText.isNotBlank()) {
                        if (collected.isNotEmpty()) collected.append('\n')
                        collected.append(partText)
                    }
                }
                if (collected.isNotBlank()) return collected.toString()
            }

            // 3. Ollama native /api/chat & /api/generate, or Anthropic-style content array
            val directMsg = extractContentValue(root.optJSONObject("message")?.opt("content")).trim()
            if (directMsg.isNotBlank()) return directMsg
            val directResponse = optNonNullString(root, "response").trim()
            if (directResponse.isNotBlank()) return directResponse
            val rootContent = extractContentValue(root.opt("content")).trim()
            if (rootContent.isNotBlank()) return rootContent

            throw IllegalStateException("Respons API tidak memuat choices/message yang valid.")
        }
    }
}
