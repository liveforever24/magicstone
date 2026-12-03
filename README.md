# Magicstone v1.0.0

Aplikasi Android admin pendamping ekosistem **YlowstoneTV** — Pure Kotlin, Jetpack Compose AMOLED, tanpa Termux/Linux container.

## Modul Utama
- **Vault (AES-256-GCM + `FLAG_SECURE`):** Simpan Token Vercel & GitHub Fine-Grained PAT terenkripsi di Android Keystore.
- **Scanner Pro:** Parser multi-format & impor `.txt`, scan paralel 8-lane, Stealth Byte-Level Stream Probe (MPEG-TS/HLS), dan 1-tap kirim/tukar anak ke Virtual Hub.
- **Virtual Hub & 2 Filter Ketat:** Manajemen Wadah Induk (`/api/hub`) + anak `mergeInto`, 2 filter pemecah (Live UK/US/ID/MY + Broadcaster EN + Adult; VOD/Seri anti-region luar + Adult penuh), kelola UA, Dual PIN, Audit Adult, & Backup/Restore WIB.
- **1-Klik Deploy Vercel:** Validasi JSON, auto-snapshot backup WIB, update Env Var atomik, & live redeploy tracker.
- **GitHub ZIP Patcher:** Ekstrak ZIP di RAM, Smart CI Detector (`[skip ci]` otomatis buat patch backend), & 1 commit atomik via GitHub Git Data API.

## Release Keystore (GitHub Secrets Opsional)
Tambahkan 4 secrets di repo `liveforever24/magicstone` untuk signing release permanen:
- `MS_KEYSTORE_BASE64` (`base64 -w 0 magicstone.jks`)
- `MS_KEYSTORE_PASSWORD`
- `MS_KEY_ALIAS`
- `MS_KEY_PASSWORD`
