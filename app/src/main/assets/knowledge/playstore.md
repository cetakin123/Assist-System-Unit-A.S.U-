packages: com.android.vending
## Google Play Store
- Cari: ketuk kolom "Telusuri aplikasi & game"/"Search apps & games" → ketik nama → pilih hasil yang nama DAN pengembangnya cocok (banyak aplikasi tiruan).
- Lebih cepat bila package diketahui: `open_url` ke `https://play.google.com/store/apps/details?id=<package>` (terbuka langsung di Play Store).
- Tombol: "Instal"/"Install", "Buka"/"Open", "Perbarui"/"Update", "Copot"/"Uninstall". Setelah Instal, tunggu dengan syarat `expect="Buka|Open"` (timeout_s hingga 20) daripada membaca layar berulang.
- Aplikasi berbayar/pembelian dalam aplikasi: JANGAN konfirmasi pembayaran; serahkan ke pengguna.
