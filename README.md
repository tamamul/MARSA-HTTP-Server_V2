# MARSA HTTP Server

Ubah HP Android menjadi HTTP file server. File di folder yang dipilih bisa dibuka dari browser perangkat lain di WiFi yang sama.

## Cara pakai
1. Install APK, buka aplikasi (izinkan notifikasi).
2. Tekan **Pilih folder**, pilih folder yang mau dibagikan.
3. Tekan **START**. Alamat (default port 8080) dan QR Code akan muncul.
4. Di perangkat lain (WiFi yang sama), scan QR atau buka alamat + token, contoh `http://192.168.1.10:8080/?t=TOKEN`.

Fitur browser: grid/list, thumbnail, preview foto, video player (HTTP Range), upload (klik atau drag & drop), download, folder baru, rename, hapus, search, filter jenis, sorting.

Semua `/api/*` butuh token. Token ada di QR / tombol **Copy alamat**.

## Build
**GitHub Actions**: push ke `main`, lalu ambil APK di tab Actions > run terbaru > Artifacts (`MARSA-HTTP-Server-debug-apk`).

**Lokal** (JDK 17 + Android SDK, Gradle 8.7):
```
gradle assembleDebug
```
APK: `app/build/outputs/apk/debug/app-debug.apk`

## Struktur
- `app/src/main/java/com/marsa/httpserver/` : dashboard (Compose), `ServerService` (foreground service)
- `.../server/` : `FileServer` (Ktor CIO), `SafStore` (akses folder SAF), `Thumbs`
- `app/src/main/assets/web/` : halaman browser (HTML/CSS/JS), terpisah dari kode server
