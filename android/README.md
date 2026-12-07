# Aplikasi Android — Laras TTS

Struktur proyek Kotlin + Jetpack Compose yang terhubung ke server lokal
`http://127.0.0.1:8080` (bukan API cloud).

## Isi

```
android/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
└── app/
    ├── build.gradle.kts
    └── src/main/
        ├── AndroidManifest.xml
        └── java/id/laras/tts/
            ├── MainActivity.kt   # UI Compose + pemutar + simpan
            └── ApiClient.kt      # OkHttp: /tts, /history, /audio, /voice/reference
```

Fitur yang sudah ditulis:

- **ikon adaptif** sendiri (gelombang suara di atas gradasi ungu–teal, plus
  varian `monochrome` untuk ikon bertema Android 13+),
- tema Compose kustom: palet ungu/teal, sudut membulat, **mode gelap** otomatis,
  tepi-ke-tepi (edge-to-edge),
- kartu header bergradasi + indikator status server (Tersambung/Terputus),
- **tombol Generate selalu terlihat** di bilah bawah (tidak lagi terdorong
  keluar layar seperti layout lama),
- pemutar dengan **progress bar yang bisa digeser**, tombol putar/jeda/stop,
- kolom input teks panjang (mengikuti `max_text_chars` server, default 20.000),
  dengan hitungan karakter, jumlah kata, dan perkiraan durasi audio,
- slider **Percobaan internal** (1–2): engine mencoba 1–2 kali lalu memilih
  yang terbaik. **Hasil selalu 1 berkas audio**, bukan 2 — angka ini bukan
  jumlah hasil. Permintaan identik dalam 10 menit dipakai ulang oleh server
  (`x-cache: dedupe`), jadi riwayat tidak menumpuk,
- sakelar **Prosodi ekspresif** (default **mati** = satu lintasan engine,
  paling natural; nyalakan untuk jeda kontekstual + intonasi tanya),
- **preset narasi**: Natural Storytelling, Emotional Storytelling,
  Dramatic Storytelling, Casual Conversation (mengisi gaya + slider sekaligus),
- **pilihan gaya**: Natural, Sedih, Ceria, Penasaran, Serius, Dramatis, Tenang,
- **kejernihan suara**: Original, Natural, Clear, Soft,
- slider **kecepatan** (0,7–1,3×), **intensitas ekspresi** (0–1),
  **durasi jeda** (0,5–2×), **kealamian** (0–1),
- sakelar **jeda sadar konteks** dan **intonasi tanya**,
- tombol **Pratinjau suara** (kalimat contoh, cepat) dan **Reset**,
- **persentase progres** saat sintesis (dari `POST /tts/job` + polling), lengkap
  dengan fase, jumlah bagian, dan detik berjalan,
- tombol **Batal** untuk menghentikan sintesis panjang (server ikut membatalkan job),
- tombol **Bagikan** (MP3 siap kirim ke aplikasi lain lewat FileProvider),
- **Simpan** MP3 ke folder pilihan pengguna (Storage Access Framework, izin
  disimpan permanen; tombol **Ganti folder** kalau mau pindah),
- **hapus riwayat** per item dengan konfirmasi (sekaligus hapus berkas di server),
- pengaturan & teks tersimpan saat layar diputar (`rememberSaveable`),
- tombol **Play/Pause/Stop** dan progress pemutar yang bisa digeser,
- pilih rekaman referensi dari penyimpanan (`ACTION_OPEN_DOCUMENT`, audio/*)
  lalu unggah ke `/voice/reference`,
- daftar **riwayat** dari `/history`, bisa diputar ulang lewat `/audio/{id}`.

## Build

**Sudah berhasil dikompilasi di Termux**: APK debug 9,6 MB.

Lokasi hasil build:

- `android/app/build/outputs/apk/debug/app-debug.apk`
- salinan siap-install: `/storage/emulated/0/Download/LarasTTS-debug.apk`

Perintah build (dari root proyek):

```bash
cd android
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export ANDROID_HOME=/root/android-sdk ANDROID_SDK_ROOT=/root/android-sdk
export PATH=$JAVA_HOME/bin:$PATH
./gradlew assembleDebug --no-daemon
```

Butuh: JDK 17, Android SDK 35 (platform 35 + build-tools 35.0.0), Gradle 8.9
(dirancang lewat `gradle wrapper`), dan `qemu-user-static` di Termux.

### Kenapa perlu qemu (khusus Termux ARM64)

Plugin Android (AGP) hanya menyediakan `aapt2` binary **x86-64**. Di Termux
ARM64 binary itu gagal jalan ("AAPT2 Daemon startup failed"), walau build
sebelumnya tampak normal. Solusinya: bungkus aapt2 dengan qemu lalu arahkan
Gradle ke wrapper tersebut.

Berkas yang dipakai:

- `/root/android-sdk/tools-arm/aapt2b/aapt2.real` — binary x86-64 asli
- `/root/android-sdk/tools-arm/aapt2b/aapt2` — wrapper:
  `#!/bin/sh` + `exec /usr/bin/qemu-x86_64 -cpu max .../aapt2.real "$@"`
- `/root/.gradle/gradle.properties`:
  `android.aapt2FromMavenOverride=/root/android-sdk/tools-arm/aapt2b/aapt2`

Catatan: override sengaja ditaruh di `~/.gradle/gradle.properties` (bukan
`android/gradle.properties`) supaya proyek tetap bersih dan bisa dibuild normal
di komputer/Android Studio tanpa qemu.

Langkah mengulang kalau cache Gradle terhapus:

```bash
# 1) siapkan folder + ekstrak aapt2 dari cache (setelah dependency terunduh)
mkdir -p /root/android-sdk/tools-arm/aapt2b
JAR=$(find /root/.gradle/caches/modules-2 -name 'aapt2-*-linux.jar' | head -1)
cd /tmp && rm -rf apx && mkdir apx && cd apx && unzip -o "$JAR"
cp aapt2 /root/android-sdk/tools-arm/aapt2b/aapt2.real
chmod +x /root/android-sdk/tools-arm/aapt2b/aapt2.real

# 2) buat wrapper + daftarkan override
printf '#!/bin/sh\nexec /usr/bin/qemu-x86_64 -cpu max /root/android-sdk/tools-arm/aapt2b/aapt2.real "$@"\n' \
  > /root/android-sdk/tools-arm/aapt2b/aapt2
chmod +x /root/android-sdk/tools-arm/aapt2b/aapt2
echo 'android.aapt2FromMavenOverride=/root/android-sdk/tools-arm/aapt2b/aapt2' \
  >> /root/.gradle/gradle.properties

# 3) build
cd ~/laras-tts-server/android && ./gradlew assembleDebug --no-daemon
```

Pada PC/Android Studio biasa, cukup `./gradlew assembleDebug` — tanpa langkah
qemu di atas. Wrapper `gradlew` dan `gradle/wrapper/*` sudah disertakan.

### Pasang APK

APK ada di folder **Download** ponsel. Buka lewat aplikasi Files → ketuk
`LarasTTS-v1.0-debug.apk` → izinkan "Install unknown apps" untuk Files.

Belum diuji di perangkat (tidak ada `adb` device di Termux saat build).
Yang sudah terverifikasi: paket `id.laras.tts`, minSdk 26, targetSdk 35,
label "Laras TTS", izin INTERNET, dan `usesCleartextTraffic="true"`.

## Menghubungkan ke server

1. Jalankan server di Termux: `~/laras-tts-server/start.sh`.
2. Pastikan Termux tidak dibunuh Android: matikan optimasi baterai untuk Termux.
3. Buka aplikasi → status di atas layar akan menunjukkan hasil `/health`.

`127.0.0.1` di aplikasi menunjuk loopback perangkat, tempat Termux listen.
Manifest memakai `usesCleartextTraffic="true"` karena server lokal memakai HTTP,
bukan HTTPS. Server tetap hanya bind ke `127.0.0.1`, jadi tidak terbuka ke LAN.

Kalau perangkat/ROM memblokir loopback antar-aplikasi, opsi:

- gunakan `adb forward tcp:8080 tcp:8080` lalu akses dari emulator/PC, atau
- ubah `BIND` di `scripts/env.sh` ke IP LAN perangkat dan tambahkan proteksi
  (token/reverse proxy) — **hanya** di jaringan tepercaya.

## Catatan

- `ApiClient.baseUrl` bisa diubah saat runtime (mis. `http://192.168.1.5:8080`).
- Timeout baca 300 detik karena sintesis CPU bisa puluhan detik.
- Hasil TTS disimpan sementara di `cacheDir` untuk diputar; "Simpan audio"
  menyalinnya ke Downloads.
