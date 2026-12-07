# Rangefinder Cam

Aplikasi kamera pribadi untuk **Xiaomi 11T** yang berjalan di ROM berbasis AOSP. Tujuannya: perilaku kamera yang stabil seperti aplikasi bawaan HyperOS, dengan antarmuka bergaya rangefinder yang minimalis.

> **Status: beta (`v0.1.0-beta`).** Aplikasi masih dalam pengembangan awal. Gunakan untuk uji coba, bukan sebagai satu-satunya kamera harian. Bug dan perilaku tidak terduga mungkin terjadi.

## Daftar isi

- [Fitur](#fitur)
- [Persyaratan](#persyaratan)
- [Instalasi](#instalasi)
- [Cara pakai](#cara-pakai)
- [Membangun dari sumber](#membangun-dari-sumber)
- [Membuat capability dump](#membuat-capability-dump)
- [Batasan yang diketahui](#batasan-yang-diketahui)
- [Struktur proyek](#struktur-proyek)
- [Peta jalan](#peta-jalan)
- [Melaporkan bug](#melaporkan-bug)
- [Catatan merek dagang](#catatan-merek-dagang)
- [Lisensi](#lisensi)

## Fitur

Centang menunjukkan fitur yang sudah ada di rilis beta ini. Sesuaikan daftar dengan kondisi kode sebelum merilis.

**Foto dan video**

- [ ] Preview 4:3 dan jepret JPEG
- [ ] Rekam video 4K (maksimum 4K 60 fps, hanya bila dilaporkan HAL; jika tidak, turun ke 4K 30 fps)
- [ ] Ganti lensa: ultrawide 0.6x, utama 1x, crop 2x, kamera depan
- [ ] Simpan ke galeri lewat `MediaStore` dengan EXIF
- [ ] Tap-to-focus, kunci AE, kompensasi eksposur
- [ ] Flash, timer, grid, level horizon

**Stabilitas**

- [ ] Satu sesi kamera yang hidup lama (tanpa pembuatan ulang sesi yang tidak perlu)
- [ ] Penanganan `onDisconnected` dan `onError` dengan buka ulang bertahap
- [ ] `ThermalGuard`: menurunkan beban saat suhu perangkat naik
- [ ] Tiga tingkat fallback (penuh, aman, darurat CameraX)
- [ ] Menu debug dengan uji soak otomatis

**Direncanakan** (belum ada di beta ini): mode Pro dan RAW DNG, profil warna Autentik/Vibran dengan 3D LUT, frame line 28/35/50/75 mm, histogram dan focus peaking, macro, dokumen, HDR, Night, Portrait, dan integrasi priv-app ke ROM. Lihat [Peta jalan](#peta-jalan).

## Persyaratan

| Komponen | Kebutuhan |
| --- | --- |
| Perangkat | Xiaomi 11T |
| Sistem operasi | ROM berbasis AOSP, Android 14 (API 34) atau lebih baru |
| HAL kamera | Blob kamera dari HyperOS yang cocok dengan versi vendor ROM |
| Bahasa | Java 17 |
| Build | Android Studio dengan Android SDK stabil terbaru |

Aplikasi dirancang khusus untuk 11T. Perangkat lain mungkin berjalan, tetapi tidak diuji dan tidak didukung.

## Instalasi

1. Buka halaman **Releases** repositori ini dan unduh `RangefinderCam-v0.1.0-beta.apk`.
2. Pasang lewat adb:

   ```bash
   adb install -r RangefinderCam-v0.1.0-beta.apk
   ```

   Atau salin APK ke ponsel dan pasang dari pengelola berkas (izinkan pemasangan dari sumber ini).
3. Buka aplikasi dan berikan izin **Kamera** dan **Mikrofon** saat diminta.

Verifikasi berkas unduhan dengan checksum yang tercantum di catatan rilis:

```bash
sha256sum RangefinderCam-v0.1.0-beta.apk
```

## Cara pakai

- Geser pemilih lensa di bagian bawah untuk berpindah antara 0.6x, 1x, 2x, dan kamera depan.
- Ketuk layar untuk memfokus; tahan untuk mengunci AE.
- Pilih mode **Foto** atau **Video** lewat bilah mode.
- Hasil tersimpan di galeri (folder `DCIM/RangefinderCam`).
- Menu debug (uji soak) bersifat tersembunyi; cara membukanya tercantum di catatan rilis.

## Membangun dari sumber

```bash
git clone https://github.com/Sypdn/<nama-repo>.git
cd <nama-repo>
./gradlew assembleDebug
```

APK hasil build ada di `app/build/outputs/apk/debug/`. Untuk membuka di Android Studio: **File > Open**, pilih folder proyek, tunggu sinkronisasi Gradle selesai, lalu jalankan di perangkat 11T.

Pengaturan utama (`app/build.gradle`):

- `minSdk 34` (Android 14)
- `targetSdk 35`, `compileSdk 35` (sesuaikan dengan SDK stabil terbaru)
- Java 17, ViewBinding

## Membuat capability dump

Kemampuan kamera yang tersedia berbeda antar ROM dan versi HAL. Aplikasi memeriksa kapabilitas ini dan hanya menampilkan fitur yang didukung.

1. Buka **CapabilityDumpActivity** dari menu pengaturan.
2. Ketuk **Bagikan** untuk mendapatkan `capability_dump.json`.
3. Lampirkan berkas ini saat melaporkan bug.

Isinya mencakup ID kamera logis dan fisik, hardware level, stream configuration, rentang fps/ISO/shutter, mode stabilisasi, dan hasil `CamcorderProfile` (termasuk apakah 4K 60 fps tersedia).

## Batasan yang diketahui

- Video dibatasi 4K 60 fps. Tidak ada 8K.
- Ketersediaan 4K 60 fps, ultrawide, dan macro bergantung pada apa yang dilaporkan HAL di ROM kamu.
- Tanpa OIS pada kamera utama; stabilisasi video bergantung pada EIS dari HAL.
- Fitur pemrosesan sendiri (Night, Portrait, HDR) belum ada di beta ini.
- Setelah mengganti blob kamera atau memperbarui ROM, jalankan ulang uji dasar (buka-tutup kamera, jepret, rekam).

## Struktur proyek

```
app/src/main/java/id/sypdn/rangefinder/
├── camera/       CameraController, SessionManager, CapabilityRepository,
│                 CaptureEngine, VideoEngine, ThermalGuard, FallbackController
├── processing/   ColorProfile, LutLoader, GlRenderer, ToneCurve, HistogramAnalyzer
├── storage/      MediaStoreSaver, ExifWriter, DngWriter, SegmentRecorder
├── ui/           MainActivity, ViewfinderView, DialView, FrameLineOverlay,
│                 HistogramView, LensSelectorView, ModeBarView, SettingsActivity
├── model/        CaptureMode, LensInfo, CaptureSettings, CameraState
└── util/         HandlerThreads, Logger, Permissions
```

Semua operasi kamera berjalan di satu `HandlerThread` khusus. Pemrosesan berat dan penulisan berkas berjalan di executor terpisah, tidak pernah di thread UI.

## Peta jalan

| Tahap | Isi | Status |
| --- | --- | --- |
| 0 | Riset perangkat dan capability dump | Beta |
| 1 | Fondasi stabil: preview, foto, video, ganti lensa, simpan ke galeri | Beta |
| 2 | Stabilitas video: 4K 24/30/60 fps, HEVC/AVC, EIS, segmen aman | Direncanakan |
| 3 | UI rangefinder penuh: dial, frame line, histogram, level | Direncanakan |
| 4 | Mode Pro dan RAW DNG | Direncanakan |
| 5 | Profil warna Autentik/Vibran (3D LUT) | Direncanakan |
| 6 | Macro, dokumen, HDR | Direncanakan |
| 7 | Night dan Portrait | Direncanakan |
| 8 | Integrasi priv-app ke ROM | Direncanakan |

## Melaporkan bug

Buka **Issues** di repositori ini dan sertakan:

- Versi aplikasi (`v0.1.0-beta`) dan versi ROM
- Langkah untuk mengulang masalah
- Hasil yang diharapkan dan hasil yang terjadi
- `capability_dump.json`
- Log: `adb logcat -b all -d > logcat.txt`

Untuk masalah kamera tidak bisa dibuka atau tidak ada lensa tertentu, tambahkan juga:

```bash
adb shell dumpsys media.camera > dumpsys_camera.txt
adb logcat -b all -d | grep -i avc > avc.txt
```

## Catatan merek dagang

Tampilan aplikasi terinspirasi gaya rangefinder klasik secara umum. Proyek ini **tidak berafiliasi** dengan, tidak disponsori oleh, dan tidak didukung oleh Leica Camera AG maupun Xiaomi. Nama, logo, dan aset visual dibuat sendiri. Jangan memasukkan aset milik pihak lain ke dalam repositori ini.

## Lisensi

Belum ditentukan. Tambahkan berkas `LICENSE` sebelum rilis publik, lalu perbarui bagian ini.
