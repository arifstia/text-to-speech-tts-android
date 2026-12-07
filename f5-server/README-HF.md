<!-- Metadata Hugging Face Space. Saat mengunggah ke Space, ganti nama jadi README.md -->

---
title: Laras F5 TTS Indonesia
emoji: 🎙️
colorFrom: indigo
colorTo: purple
sdk: gradio
sdk_version: 6.33.0
app_file: app.py
pinned: false
suggested_hardware: zero-a10g
short_description: F5-TTS fine-tune Bahasa Indonesia untuk aplikasi LarasTTS
license: cc-by-nc-4.0
models:
  - Eempostor/F5-TTS-INDO-FINETUNE-V2
---

# Laras F5-TTS Indonesia

Server GPU untuk aplikasi **LarasTTS**. Menerima teks, mengembalikan audio WAV
dengan suara referensi yang tetap (di sisi server, dari `ref12.wav`).

- Model: `Eempostor/F5-TTS-INDO-FINETUNE-V2` — CC-BY-NC-4.0, hanya untuk
  pemakaian pribadi / non-komersial.
- Endpoint Gradio: `api_name="tts"`.
- Batas teks per permintaan: 1.200 karakter (dipecah otomatis per kalimat).
- NFE 16 (bisa diubah lewat variabel `NFE` di Settings → Variables).

## Cara pakai dari aplikasi

Alamat Space ini:

```
https://<nama-user>-<nama-space>.hf.space
```

Tempel di aplikasi LarasTTS → **Pengaturan** → **F5 di GPU**.

## Kuota ZeroGPU

| Akun | Kuota GPU per hari |
|---|---|
| Tanpa login | 2 menit |
| Gratis | 5 menit |
| PRO | 40 menit |

Kuota dihitung dari lama GPU benar-benar dipakai, jadi teks pendek jauh lebih
hemat. Hasil dengan teks yang sama diambil dari cache (tidak memakai kuota lagi).
