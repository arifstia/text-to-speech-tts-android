# Server F5 — catatan

Isi folder:

| Berkas | Untuk |
|---|---|
| `Laras-F5-Colab.ipynb` | Colab GPU (paling cepat, gratis) |
| `app.py` + `requirements.txt` + `packages.txt` + `ref12.*` + `README-HF.md` | Hugging Face Space |

## Colab (dipakai sekarang)

1. Buka <https://colab.research.google.com/github/arifstia/text-to-speech-tts-android/blob/main/f5-server/Laras-F5-Colab.ipynb>
2. **Runtime → Change runtime type → T4 GPU**
3. Jalankan sel 1 → 2 → 3
4. Salin `https://xxxx.gradio.live` dari akhir sel 3
5. Aplikasi → Pengaturan → **F5 di GPU** → tempel → Simpan → Uji

Sel 3 harus tetap berjalan. Colab berhenti → alamat mati, jalankan ulang dan
tempel alamat baru (alamat berubah tiap sesi).

Hasil sintesis ± 4 detik audio untuk 3 kalimat di T4 (sekitar 9 detik proses).
Panggilan pertama setelah server lama menganggur bisa 30–60 detik karena model
dimuat ulang ke VRAM.

## Hugging Face Space (URL tetap)

Space: <https://huggingface.co/spaces/Arifsepsi10/laras-f5>

Berkas sudah terunggah, tetapi **ZeroGPU belum aktif** karena aturan Hugging Face:

- ZeroGPU gratis hanya untuk akun berumur ≥ 30 hari. Akun ini dibuat 7 Des 2026,
  jadi bisa dipakai 6 Jan 2027.
- Alternatif: langganan PRO ($9/bulan) → ZeroGPU langsung aktif.
- Kuota CPU gratis akun ini masih 0, jadi Space belum bisa jalan di CPU sekarang.

Setelah aktif: Space → Settings → Hardware → **ZeroGPU** → Save. Alamat tetapnya
`https://arifsepsi10-laras-f5.hf.space` bisa langsung dipakai di aplikasi tanpa
install ulang. Kuota: gratis 5 menit GPU/hari, PRO 40 menit/hari.

Untuk mengunggah ulang berkas Space: `README-HF.md` harus diganti nama menjadi
`README.md` di repo Space (metadata `sdk`, `sdk_version`, `suggested_hardware`,
`models` ada di dalamnya).

## Batas dan lisensi

- `MAKS_KARAKTER = 1200` di `app.py`, aplikasi membatasi 2.000 karakter per proses.
- NFE 16, CFG 2.0 — bisa diubah lewat env `NFE` / `CFG` di Space.
- Model `Eempostor/F5-TTS-INDO-FINETUNE-V2`, lisensi **CC-BY-NC-4.0** (non-komersial).
