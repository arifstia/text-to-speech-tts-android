# Changelog

## 2.4 — F5 di GPU

- **Mode mesin baru**: `Di HP (offline)` dan `F5 di GPU`, bisa diganti kapan saja
  di Pengaturan.
- Klien Gradio (`F5Client.kt`): normalisasi alamat, cek `/gradio_api/info`, panggil
  `/gradio_api/call/tts`, baca SSE (`generating` / `heartbeat` / `complete` / `error`),
  sambung ulang otomatis 3× kalau koneksi putus, unduh hasil dari `url` atau
  `$base/gradio_api/file=<path>`.
- Naskah dipecah otomatis (±480 karakter per panggilan) supaya stabil di GPU;
  batas 2.000 karakter per proses untuk menghemat kuota.
- Mode F5 **tidak menyalakan mesin lokal** — RAM lebih lega di HP kecil.
- Kartu rekaman referensi disembunyikan di mode F5 (suara mengikuti server).
- Status dan pesan galat membedakan mesin lokal dan F5 ("menunggu GPU", "antrean",
  "F5 belum merespons").
- Tombol **Uji** mengirim satu kalimat pendek ke F5 dan melaporkan durasi audio.

## 2.0 – 2.3 — mesin pindah ke dalam APK

- Engine Rust `laras` dibundel sebagai `liblaras.so` + `libonnxruntime.so` (1.20),
  jadi tidak perlu Termux atau server terpisah.
- Model pocket-tts Indonesia (164 MB) diunduh di dalam aplikasi, sekali saja,
  dengan progres persen dan ukuran MB.
- Engine dijalankan sebagai proses anak dengan **port dinamis**; kepemilikan proses
  diverifikasi lewat `/health` (`backend.models` harus sama dengan folder model app),
  bukan sekadar "port bisa dihubungi".
- Perbaikan panic ONNX: `GraphOptimizationLevel::All` (runtime Android 1.20 menolak
  `Level3`).
- Rekaman referensi dari HP dikonversi ke WAV 24 kHz mono di perangkat sebelum
  dikirim ke engine (Android tidak punya ffmpeg).
- Job state tetap konsisten: `percent`, `phase`, `done`, `total`, `elapsed`,
  `audio_id`, `duration`, `error`.
