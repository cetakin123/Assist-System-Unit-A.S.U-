# Third-party notices

## Mika — https://github.com/wangzan101/mika (Apache License 2.0)

Beberapa konsep kontrol ponsel di A.S.U diadaptasi dari Mika dan ditulis ulang untuk arsitektur A.S.U
(tidak ada file Mika yang disalin utuh):

- Syarat tunggu per aksi `expect` / `expect_gone` / `expect_app` / `wait_stable` (`do_steps` di Mika)
  → `app/src/main/java/com/example/core/StepConditions.kt`
- Laporan efek aksi dan baca ulang teks input (`ActionEffect` di Mika)
  → `AgentOrchestrator.kt`, `AndeeAccessibilityService.kt`
- Pengetahuan per aplikasi dalam Markdown (`knowledge/apps/<app>/APP.md` di Mika)
  → `app/src/main/java/com/example/core/AppKnowledge.kt`, `app/src/main/assets/knowledge/`
- Rujukan elemen bernomor dengan deteksi kedaluwarsa (`RefStabilizer` di Mika)

Copyright wangzan101 and Mika contributors. Licensed under the Apache License, Version 2.0:
http://www.apache.org/licenses/LICENSE-2.0

## scrcpy — https://github.com/Genymobile/scrcpy (Apache License 2.0)

Cara membuat layar virtual dari proses ber-uid shell (Context yang mengaku `com.android.shell`,
konstruktor `DisplayManager(Context)` lewat refleksi, kombinasi flag `VIRTUAL_DISPLAY_FLAG_*`) dan
injeksi input ke display tertentu (`InputManager(Global).injectInputEvent` + `InputEvent.setDisplayId`)
mengikuti pendekatan scrcpy, yang juga dipakai Mika. Kodenya ditulis ulang di
`app/src/main/java/com/example/device/vscreen/AsuShellUserService.kt`.

Copyright Genymobile and scrcpy contributors. Licensed under the Apache License, Version 2.0.

## Shizuku API — https://github.com/RikkaApps/Shizuku-API

Dipakai sebagai dependensi (`dev.rikka.shizuku:api` dan `:provider`) untuk menjalankan layanan
layar virtual sebagai uid shell. Lihat lisensi di repositori tersebut.
