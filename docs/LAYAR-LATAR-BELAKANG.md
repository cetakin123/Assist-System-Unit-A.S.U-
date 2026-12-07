# Layar Latar Belakang (layar virtual) — panduan setup

Fitur ini membuat A.S.U bisa mengerjakan tugas di **layar virtual yang tidak terlihat**. Kamu tetap bebas
memakai HP (nonton, chat, main game) sementara A.S.U membuka aplikasi dan mengetuk-ngetik di layar itu.

Cara kerjanya: aplikasi **Shizuku** menjalankan layanan kecil milik A.S.U dengan hak *shell* (sama seperti
perintah ADB). Layanan itu membuat layar virtual, membuka aplikasi di sana, dan mengirim ketukan. A.S.U
tetap membaca isi layar lewat Accessibility seperti biasa, hanya saja dari layar virtual.

Jika perangkat atau sistem tidak kompatibel (misalnya Android di bawah versi 11, Shizuku tidak aktif,
atau dibatasi oleh ROM), A.S.U otomatis tetap memakai kontrol layar standar saat ini tanpa error.

## Syarat

- Android **11 atau lebih baru** (paling stabil di Android 13+).
- Aplikasi **Shizuku** (Play Store atau GitHub RikkaApps/Shizuku).
- Accessibility A.S.U sudah aktif, seperti biasa.

## Langkah setup (sekali, ulangi bagian 2 setiap HP restart)

1. **Pasang Shizuku.**
2. **Jalankan Shizuku lewat Wireless debugging** (tanpa PC):
   - Pengaturan → Tentang ponsel → ketuk *Nomor build* 7× untuk membuka Opsi pengembang.
   - Opsi pengembang → nyalakan **Wireless debugging** (harus terhubung Wi-Fi).
   - Buka Shizuku → *Mulai melalui Wireless debugging* → *Pairing* → ikuti petunjuk kode pairing
     (notifikasi Shizuku menerima kode dari layar Wireless debugging).
   - Tekan **Mulai**. Status Shizuku harus "berjalan".
   - Alternatif dengan PC: `adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh`
     (perintah persisnya tampil di aplikasi Shizuku).
3. **Xiaomi/Redmi/POCO (MIUI/HyperOS):** di Opsi pengembang nyalakan juga
   **USB debugging (Security settings)**. Tanpa ini ketukan ke layar virtual ditolak.
4. Buka A.S.U → Pengaturan → nyalakan **Layar Latar Belakang (Shizuku)** → setujui dialog izin Shizuku.
5. Tekan **Uji nyalakan**. Bila status menjadi "Layar latar belakang aktif (#angka)", fitur siap.
   Tekan **Matikan layar latar** untuk menutupnya lagi.

> Shizuku mode **root** bisa gagal membuat layar virtual (Android memeriksa paket pemanggil).
> Bila status menyebut mode root, jalankan Shizuku lewat Wireless debugging/ADB.

## Cara memakai

Cukup minta lewat suara/teks, misalnya:

- "Kerjakan di latar belakang: buka YouTube, cari lagu Dewa 19, simpan ke playlist."
- "Tanpa mengganggu layarku, cek harga tiket di aplikasi KAI."

Agen akan memanggil `switch_screen(background)`, membuka aplikasi di layar virtual, mengerjakan tugas,
lalu menutup layar itu (`switch_screen(close)`). Kamu juga bisa bilang "kembali ke layar utama" untuk
mengembalikan kontrol tanpa menutup aplikasinya.

Layar virtual otomatis dimatikan setelah **10 menit** tidak dipakai.

## Batasan yang perlu diketahui

- **Aplikasi yang sedang terbuka di layar utama** bisa dipindah Android ke layar virtual saat dibuka
  oleh agen (dan sebaliknya hilang dari layar utama). Tutup dulu bila tidak ingin begitu.
- Di layar virtual **tidak ada launcher, status bar, atau tombol home**. Agen memakai `open_app`/`open_url`,
  dan hanya tombol *back* yang berlaku. Notifikasi, pengaturan cepat, dan `system_control` tetap di layar utama.
- Aplikasi bank/pembayaran dan layar password (FLAG_SECURE) bisa tampil **hitam** di tangkapan layar, atau
  menolak berjalan di layar virtual. Pembacaan node Accessibility biasanya tetap jalan; bila tidak,
  kerjakan di layar utama. Konfirmasi Ask Mode tetap muncul di layar utama.
- `play_youtube` di layar latar membuka **hasil pencarian** YouTube (agen lalu mengetuk videonya);
  `playstore_install` diganti dengan membuka halaman Play Store lewat `open_url`.
- Seret-lepas (`drag_drop`) di layar latar hanya perkiraan (geser lambat).
- Keyboard layar bisa muncul di layar utama saat agen mengetik; pengetikan sendiri memakai
  `ACTION_SET_TEXT`, jadi tetap masuk ke kolom di layar virtual.
- Saat layar HP mati/terkunci, sebagian ROM menjeda aplikasi di layar virtual. Paling aman layar tetap menyala.
- Shizuku berhenti setiap HP restart (mode Wireless debugging) — jalankan lagi langkah 2.

## Untuk pengembang

| Bagian | File |
|---|---|
| Kontrak AIDL (tanpa metode shell bebas) | `app/src/main/aidl/com/example/device/vscreen/IAsuShellService.aidl` |
| Layanan uid shell: buat display, `am start --display`, injeksi input, JPEG | `device/vscreen/AsuShellUserService.kt` |
| Izin Shizuku, cek kompatibilitas, bind, start/stop, idle 10 menit, status UI | `device/vscreen/VirtualScreenManager.kt` |
| Pengalihan root/ketukan/geser/screenshot/event ke display virtual | `device/AndeeAccessibilityService.kt` |
| Tool `switch_screen` + fallback otomatis ke layar utama | `device/DeviceCommsController.kt` |
| Toggle & kartu status kompatibilitas | `ui/screens/PersonaAndPermissionsScreen.kt`, `ui/AndeeViewModel.kt`, `data/SettingsRepository.kt` |
