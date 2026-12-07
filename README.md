# LarasTTS — Text-to-Speech Bahasa Indonesia untuk Android

Aplikasi TTS mandiri: mesin suara berjalan **di dalam HP** (tanpa Termux, tanpa
server sendiri), dengan opsi kualitas **F5-TTS** lewat GPU saat butuh suara yang
paling natural.

[![Release](https://img.shields.io/github/v/release/arifstia/text-to-speech-tts-android?label=APK&color=6366f1)](https://github.com/arifstia/text-to-speech-tts-android/releases/latest)

## Dua mode

| Mode | Mesin | Internet | Kelebihan |
|---|---|---|---|
| **Di HP (offline)** | `liblaras.so` (Rust) + ONNX Runtime, di dalam APK | hanya saat unduh model pertama kali (164 MB) | cepat, hemat kuota, jalan di mana saja |
| **F5 di GPU** | server F5-TTS fine-tune Indonesia (Colab / Hugging Face Space) | ya | suara paling natural, HP tidak terbebani |

Mode offline tidak menyalakan server apa pun di latar belakang: engine dijalankan
sebagai proses anak dengan port yang diminta ke sistem, lalu dicek lewat `/health`
supaya aplikasi tidak salah bicara dengan proses lain.

## Fitur

- Naskah panjang: dipecah per bagian, ada progres (`bagian 2/5`), bisa dibatalkan.
- Riwayat hasil, putar ulang, geser posisi, **Simpan**, dan **Bagikan** (MP3).
- Rekaman referensi sendiri (mode offline) untuk mengganti karakter suara.
- Gaya suara: Natural, Sedih, Ceria, Penasaran, Serius, Dramatis, Tenang —
  plus preset narasi, kecepatan, intensitas ekspresi, dan jeda.
- Naskah, pengaturan, dan folder simpan tersimpan permanen (selamat dari app ditutup).
- Pemantauan job dilanjutkan otomatis kalau aplikasi sempat ditutup.
- Tema gelap, edge-to-edge, dan tata letak yang tidak tertutup keyboard.
- Pesan galat berbahasa Indonesia, bukan kode mentah.

## Arsitektur

```
app/                     aplikasi Android (Kotlin + Jetpack Compose)
  src/main/jniLibs/      liblaras.so + libonnxruntime.so (arm64-v8a)
  src/main/assets/ref/   suara referensi bawaan
f5-server/               server F5-TTS (Colab / Hugging Face Space)
```

Model offline: [pocket-tts-indonesian](https://huggingface.co/anak10thn/pocket-tts-indonesian)
(ONNX, CC-BY-4.0), diunduh aplikasi saat pertama dibuka.

Protokol lokal (dipakai `ApiClient.kt`):

```
GET  /health
POST /tts/job        {"text": "...", ...}
GET  /tts/job/{id}   percent, phase, done, audio_id, duration, error
GET  /audio/{id}
GET  /history
POST /voice/reference
```

## Build

Butuh **JDK 17** dan **Android SDK 35**. Gradle wrapper sudah disertakan.

```bash
export JAVA_HOME=/path/ke-jdk-17
export ANDROID_HOME=/path/ke/android-sdk
./gradlew assembleDebug
# hasil: app/build/outputs/apk/debug/app-debug.apk
```

Untuk build rilis bertanda tangan, lihat [BUILD.md](BUILD.md). Keystore rilis
sengaja **tidak** disertakan di repo.

## F5 di GPU

Berkas server ada di [`f5-server/`](f5-server/). Cara tercepat, gratis:

[![Open In Colab](https://colab.research.google.com/assets/colab-badge.svg)](https://colab.research.google.com/github/arifstia/text-to-speech-tts-android/blob/main/f5-server/Laras-F5-Colab.ipynb)

1. Buka tautan di atas → **Runtime → Change runtime type → T4 GPU**.
2. Jalankan sel 1 → 2 → 3.
3. Salin alamat `https://xxxx.gradio.live` yang muncul.
4. Aplikasi → **Pengaturan → F5 di GPU** → tempel alamat → **Simpan → Uji**.

Sel 3 harus tetap berjalan selama server dipakai. Kalau Colab berhenti, jalankan
ulang dan tempel alamat baru. Versi URL tetap bisa memakai Hugging Face Space —
lihat [`f5-server/CATATAN.md`](f5-server/CATATAN.md).

## Lisensi & kredit

- Kode aplikasi ini: **MIT** (lihat [LICENSE](LICENSE)).
- Model pocket-tts Indonesia: **CC-BY-4.0**, oleh [anak10thn](https://huggingface.co/anak10thn).
- Model F5 Indonesia: **CC-BY-NC-4.0** ([Eempostor/F5-TTS-INDO-FINETUNE-V2](https://huggingface.co/Eempostor/F5-TTS-INDO-FINETUNE-V2)) — non-komersial.
- Engine [laras-tts](https://github.com/Urdemonlord/laras-tts): MIT / Apache-2.0.
