# API Reference

Base URL: `http://127.0.0.1:8080`

Dokumentasi interaktif (Swagger): `http://127.0.0.1:8080/docs`

Semua respons error:

```json
{"ok": false, "error": "pesan yang bisa dibaca"}
```

Kecuali error validasi skema (422) dari FastAPI, yang memakai bentuk `{"detail": [...]}`.

---

## GET /health

Status server + engine.

```bash
curl http://127.0.0.1:8080/health
```

```json
{
  "ok": true,
  "server": "up",
  "engine": "laras",
  "engine_reachable": true,
  "engine_version": "0.2.1",
  "lang": "id",
  "bind": "127.0.0.1:8080",
  "reference": "ref/reference-140d0fcb1f9a.wav",
  "reference_exists": true,
  "models_present": true,
  "time": "2026-12-06T14:43:26+00:00"
}
```

`ok` bernilai `true` hanya kalau engine Laras menjawab.

---

## POST /tts

Sintesis teks → satu berkas WAV (24 kHz mono PCM16).

Body JSON:

| Field | Tipe | Wajib | Keterangan |
|---|---|---|---|
| `text` | string | ya | 1–20.000 karakter (`MAX_TEXT_CHARS`) |
| `takes` | int | tidak | 1–5, default 3. `1` = cepat, `3` = kualitas terbaik. **Selalu menghasilkan satu berkas** — engine mencoba N kali lalu memilih yang terbaik, bukan menyimpan N audio |
| `voice` | string | tidak | path absolut referensi lain; default `ref/current.txt` |
| `emotion` | string | tidak | `natural` (default), `sad`, `happy`, `curious`, `serious`, `dramatic`, `calm` |
| `speed` | float | tidak | 0,7–1,3 (default 1,0) |
| `expressiveness` | float | tidak | 0,0–1,0 (default 0,7) — seberapa kuat preset diterapkan |
| `pause_scale` | float | tidak | 0,5–2,0 (default 1,0) |
| `naturalness` | float | tidak | 0,0–1,0 (default 0,85) — 0 = pengaruh gaya ditekan, jeda dasar tetap |
| `context_pauses` | bool | tidak | default `true`. Jeda mengikuti konteks kalimat/paragraf, bukan hanya tanda baca |
| `intonation` | bool | tidak | default `true`. Kontur naik di ekor kalimat tanya dan kalimat menggantung |
| `story_preset` | string | tidak | `natural_story`, `emotional_story`, `dramatic_story`, `casual_conversation`. Field yang dikirim eksplisit menang atas preset |
| `prosody` | bool | tidak | default `false` (satu lintasan engine = paling natural). `true` = aktifkan jeda kontekstual + intonasi |
| `audio_preset` | string | tidak | `original`, `natural` (default), `clear`, `soft` — lihat bagian kejernihan |
| `output_sr` | int | tidak | `24000` (default) atau `48000` (soxr, untuk pemutaran Android) |
| `longform` | bool | tidak | default `true`. Teks >20 kata dipecah gateway sendiri (lihat catatan bug di bawah) |

Batas karakter diatur lewat `MAX_TEXT_CHARS` di `scripts/env.sh` (default
20.000 ≈ 18 menit audio). Nilai aktif ikut dikirim di `/health` dan `/settings`.

Teks panjang otomatis dipecah per kalimat oleh gateway, jadi naskah video utuh
bisa dikirim dalam satu permintaan. Waktu proses kira-kira 0,8× durasi audio
(10 menit audio ≈ 8 menit sintesis di CPU ponsel).

### Satu permintaan = satu berkas

Permintaan yang **persis sama** (teks, referensi suara, `takes`, gaya, prosodi,
preset, sample rate) dalam 10 menit terakhir tidak membuat berkas baru: server
mengembalikan `id` yang sudah ada dengan header `x-cache: dedupe`. Riwayat tidak
bertambah, jadi menekan Generate berulang-ulang atau aplikasi mengirim ulang
permintaan tidak menumpuk audio.

```bash
curl -s -X POST http://127.0.0.1:8080/tts -H 'content-type: application/json' \
  -d '{"text":"Halo.","takes":1}' -o satu.wav -D - | grep -i x-audio-id
# audio-id sama kalau diulang dalam 10 menit
```

Jendela bisa diubah lewat `DEDUPE_WINDOW` (detik; `0` = matikan dedupe).
Mau hasil baru dari teks yang sama? Ubah salah satu setelan (gaya, preset,
kecepatan) — kuncinya ikut berubah.

### Cara kerja prosodi (dan batasnya)

Engine Laras **tidak** mendukung SSML, emotion conditioning, pitch, rate, atau
style. Parameter di atas diterapkan oleh gateway:

1. teks dipecah per kalimat/frasa (paragraf dipertahankan; frasa tidak dipotong
   di tengah, dan potongan dibatasi ≤28 kata — batas aman engine),
2. tiap potong disintesis terpisah oleh engine yang sama (model & referensi tetap),
3. jeda ditentukan dari konteks: koma 170 ms, titik dua 270 ms, titik 400 ms,
   seru 430 ms, elipsis 330 ms, tanya 540 ms, akhir paragraf 640 ms, akhir
   cerita 760 ms — ditambah jeda antisipasi untuk punchline, pembuka belokan,
   dan kata penekanan; lalu dikali `pause_scale` dan gaya,
4. ada anggaran jeda: total senyap dibatasi ≤30% durasi agar tidak terputus-putus,
5. tempo & pitch tiap kalimat diatur dengan rubberband (`formant=preserved`,
   jadi warna suara tidak berubah; pitch gaya hanya ±0,5 semitone),
6. kalimat tanya diberi ramp pitch bertahap 0,3–0,6 detik terakhir
   (natural ±+2,4 st; curious ±+4,7 st) — bukan sekadar dinaikkan rata,
7. kalimat yang belum selesai (elipsis di tengah) diberi lift tipis, bukan jatuh,
8. kata penekanan: tempo −3%, napas +90 ms, +0,9 dB,
9. gain + EQ tipis per gaya, lalu loudness disamakan ke −18 LUFS.

`story_preset` mengisi `emotion`, `speed`, `expressiveness`, `pause_scale`, dan
`naturalness` sekaligus; field yang kamu kirim sendiri selalu menang. Nilai
preset ada di `GET /settings` → `prosody.story_presets`.

Ini **bukan** emosi asli dari model. Model tidak punya representasi emosi;
yang berubah adalah ritme, jeda, register, dan dinamika. Kejujuran ini penting:
"sedih" di sini berarti lebih lambat + lebih banyak jeda + sedikit lebih rendah,
bukan model yang memahami kesedihan.

```bash
curl -X POST http://127.0.0.1:8080/tts \
  -H 'content-type: application/json' \
  -d '{"text":"Selamat pagi. Ini uji suara bahasa Indonesia.","takes":3}' \
  -o hasil.wav -D -

# gaya sedih, lebih lambat, jeda lebih panjang
curl -X POST http://127.0.0.1:8080/tts \
  -H 'content-type: application/json' \
  -d '{"text":"Ada rahasia yang tidak pernah kita sadari.","takes":3,
       "prosody":true,"emotion":"sad","speed":0.95,
       "expressiveness":0.8,"pause_scale":1.2}' \
  -o sedih.wav

# preset narasi lengkap (jeda kontekstual + intonasi + gaya)
curl -X POST http://127.0.0.1:8080/tts \
  -H 'content-type: application/json' \
  -d '{"text":"Aneh, bukan? Mengapa hanya jam itu yang masih bergerak?",
       "takes":3,"prosody":true,"story_preset":"natural_story"}' -o cerita.wav

# hanya jeda kontekstual, intonasi dimatikan (untuk A/B)
curl -X POST http://127.0.0.1:8080/tts \
  -H 'content-type: application/json' \
  -d '{"text":"...","prosody":true,"intonation":false,"expressiveness":0}' -o jeda.wav

# default: satu lintasan engine (tanpa prosodi)
curl -X POST http://127.0.0.1:8080/tts \
  -H 'content-type: application/json' \
  -d '{"text":"Halo."}' -o natural.wav
```

Header tambahan: `x-emotion` (gaya hasil resolusi), `x-story-preset`,
`x-naturalness`, `x-context-pauses`, `x-intonation`, `x-units` (jumlah potongan
kalimat), `x-audio-preset`, `x-sample-rate`.

### Preset kejernihan

Urutan kerja: engine → (prosodi) → preset kejernihan → simpan.

| Preset | Rantai filter | Untuk |
|---|---|---|
| `original` | tidak ada (bit-identik dengan keluaran engine) | pembanding / arsip |
| `natural` | +1 dB @3,2 kHz, −2 dB @6,6 kHz, lowpass 7,8 kHz | default; paling dekat karakter asli |
| `clear` | +2 dB @3,2 kHz, −3 dB @6,6 kHz, lowpass 7,6 kHz, denoise >4,5 kHz | konsonan paling tegas |
| `soft` | +1,5 dB @3,2 kHz, −2,5 dB @6,6 kHz, shelf −1,5 dB, lowpass 7,2 kHz, denoise | paling halus |

Alasannya terukur, bukan selera: codec Mimi berhenti di ~8 kHz dan punya
tonjolan 6–7 kHz; referensi pengguna justru lebih lemah di 6–7 kHz dan lebih
kuat di 3–4 kHz. Preset mengembalikan keseimbangan itu. Tidak ada klaim bahwa
ini "menambah detail" — detail di atas 8 kHz memang tidak ada di model.

`/tts/stream` selalu memakai `original` (filter tidak bisa dipotong per chunk
tanpa reset state); gunakan `/tts` bila ingin preset.

### Teks panjang (bug engine 0.2.1)

Engine memecah teks >20 kata sendiri, tetapi penyambungannya salah: untuk
narasi 167 kata, `x-duration` melaporkan 61,84 s sementara berkas WAV hanya
30,00 s — separuh teks hilang tanpa error. Karena itu gateway memecah teks
menjadi potongan <=20 kata, menyintesis tiap potongan, lalu menyambung PCM
dengan header WAV yang benar (jeda 200 ms antarkalimat, 500 ms antarparagraf).
`x-cache` bernilai `longform` dan `x-units` menunjukkan jumlah potongan.
`longform=false` mengembalikan perilaku lama (berguna hanya untuk debug).

Header respons:

| Header | Isi |
|---|---|
| `x-duration` | durasi audio (detik) |
| `x-wer` | WER take terpilih (kosong bila ASR nonaktif) |
| `x-cache` | `hit` / `miss` |
| `x-audio-id` | nama berkas di `data/output/` |
| `x-audio-url` | URL pemutaran ulang, `/audio/{id}` |

Audio juga disimpan di `data/output/` dan dicatat di `data/history.jsonl`
(maksimal 200 berkas, yang lama dihapus).

---

## POST /tts/job (+ GET / DELETE)

Sama seperti `/tts`, tetapi sintesis berjalan di latar belakang sehingga progresnya
bisa dipantau — dipakai aplikasi Android untuk menampilkan persentase dan tombol Batal.

```bash
JOB=$(curl -s -X POST http://127.0.0.1:8080/tts/job \
  -H 'content-type: application/json' \
  -d '{"text":"Naskah panjang...","takes":1}' \
  | python3 -c 'import json,sys;print(json.load(sys.stdin)["job_id"])')

curl -s "http://127.0.0.1:8080/tts/job/$JOB"          # pantau progres
curl -s -X DELETE "http://127.0.0.1:8080/tts/job/$JOB"  # batalkan
```

Contoh status:

```json
{
  "id": "57183951052e",
  "state": "running",
  "percent": 50.0,
  "phase": "sintesis",
  "done": 1,
  "total": 2,
  "elapsed": 12.4,
  "audio_id": null,
  "duration": null,
  "error": null,
  "cancelled": false
}
```

| Field | Arti |
|---|---|
| `state` | `queued` → `running` → `done` / `error` / `cancelled` |
| `percent` | 0–100; 5–95 mengikuti potongan yang selesai, 96–99 post-processing |
| `phase` | `menyiapkan teks`, `sintesis`, `normalisasi suara`, `merapikan audio`, `menyimpan`, `selesai` |
| `done` / `total` | potongan kalimat selesai / jumlahnya |
| `audio_id` | nama berkas hasil (dipakai `/audio/{id}`), terisi saat `done` |

Hasil job tetap masuk riwayat. `DELETE` menghentikan setelah potongan yang sedang
diproses selesai, jadi tidak ada berkas setengah jadi.

---

## POST /tts/stream

Sama seperti `/tts`, tetapi audio dikirim **per kalimat** sehingga suara pertama
keluar jauh lebih cepat untuk teks panjang.

Query: `fmt=wav` (default) atau `fmt=pcm` (PCM mentah 24 kHz mono 16-bit).

```bash
# WAV mengalir
curl -sN -X POST http://127.0.0.1:8080/tts/stream \
  -H 'content-type: application/json' \
  -d '{"text":"Kalimat pertama. Kalimat kedua. Kalimat ketiga."}' \
  -o hasil-stream.wav

# PCM ke pemutar
curl -sN -X POST 'http://127.0.0.1:8080/tts/stream?fmt=pcm' \
  -H 'content-type: application/json' \
  -d '{"text":"..."}' \
  | ffplay -f s16le -ar 24000 -ac 1 -
```

Header: `x-stream` (1 = mengalir, 0 = dari cache utuh), `x-chunks`, `x-cache`,
`x-takes`.

Catatan: pemecahan per kalimat aktif untuk teks > 20 kata (`CHUNK_MIN_WORDS`).
Kalimat pendek tetap menunggu satu take selesai. `/tts/stream` tidak menulis cache
baru.

Saat `prosody=true`, streaming mengirim PCM per kalimat **setelah**
diberi tempo/pitch/jeda; loudness tiap potong sudah −18 LUFS dari engine, jadi
tidak ada normalisasi akhir (normalisasi butuh seluruh audio). Pakai `fmt=pcm`
untuk pemutaran; WAV streaming memakai ukuran `0xFFFFFFFF` dan aman untuk
ffmpeg/mpv, bukan semua browser.

---

## GET /settings

Konfigurasi aktif dan info referensi.

```bash
curl http://127.0.0.1:8080/settings
```

```json
{
  "engine": "laras",
  "engine_url": "http://127.0.0.1:18080",
  "bind": "127.0.0.1:8080",
  "language": "id",
  "output_format": "WAV 24 kHz mono PCM16",
  "takes_default": 3,
  "max_text_chars": 20000,
  "max_upload_mb": 25,
  "reference": {
    "path": "ref/reference-140d0fcb1f9a.wav",
    "exists": true,
    "duration_seconds": 15.25,
    "size_bytes": 732238
  },
  "models_present": true,
  "history_entries": 3
}
```

---

## POST /voice/reference

Ganti rekaman referensi (multipart, field `file`). Tidak perlu restart server.

```bash
curl -X POST http://127.0.0.1:8080/voice/reference \
  -F "file=@/storage/emulated/0/konten/my voice/suara saya.mp3"
```

```json
{
  "ok": true,
  "reference": "/root/laras-tts-server/ref/reference-140d0fcb1f9a.wav",
  "duration_seconds": 15.25,
  "sample_rate": 24000,
  "channels": 1,
  "source_format": "mp3",
  "message": "Rekaman referensi diganti. Sintesis berikutnya memakai suara ini."
}
```

Diterima: `.mp3 .wav .m4a .ogg .oga .flac .aac .opus`, maksimal 25 MB,
durasi 3–60 detik (ideal 10–15 detik).

Kesalahan yang diuji:

| Input | Respons |
|---|---|
| file acak berekstensi .wav | `400 Berkas audio tidak bisa dibaca...` |
| file .txt | `415 Format tidak didukung...` |
| audio 2 detik | `400 Rekaman terlalu pendek (2.0 s)...` |
| >25 MB | `413 Berkas melebihi 25 MB` |
| >60 detik | `400 Rekaman terlalu panjang...` |

Berkas disimpan sebagai `ref/reference-<sha12>.wav`; lima referensi terakhir
dipertahankan. Referensi aktif ditunjuk oleh `ref/current.txt`.

---

## GET /history

Riwayat sintesis terbaru (default 50, maksimal 200).

```bash
curl 'http://127.0.0.1:8080/history?limit=10'
```

```json
{
  "items": [
    {
      "id": "20261206-214346-9ecfe9.wav",
      "text": "Selamat pagi...",
      "duration": "3.76",
      "wer": null,
      "cache": "hit",
      "voice": "ref/reference-140d0fcb1f9a.wav",
      "takes": 1,
      "created": "2026-12-06T14:43:46+00:00",
      "bytes": 180524
    }
  ]
}
```

---

## GET /audio/{nama}

Unduh/pemutar hasil berdasarkan `id` dari riwayat.

```bash
curl -o ulang.wav http://127.0.0.1:8080/audio/20261206-214346-9ecfe9.wav
```

Nama divalidasi dengan regex `YYYYMMDD-HHMMSS-hex6.wav`, jadi tidak bisa dipakai
untuk path traversal.

### Format MP3

Tambahkan `?format=mp3` (libmp3lame `-q:a 2`). Hasil konversi di-cache sebagai
`{id}.mp3` di `data/output`, jadi permintaan kedua instan. Ukurannya jauh lebih
kecil: 57 detik audio ≈ 0,5 MB MP3 vs 2,7 MB WAV.

```bash
curl -o hasil.mp3 'http://127.0.0.1:8080/audio/20261206-214346-9ecfe9.wav?format=mp3'
```

### DELETE /audio/{nama}

Hapus WAV, cache MP3, dan baris riwayatnya sekaligus.

```bash
curl -X DELETE http://127.0.0.1:8080/audio/20261206-214346-9ecfe9.wav
# {"ok":true,"deleted":"20261206-214346-9ecfe9.wav"}
```

---

## Batas & kode status

| Kode | Arti |
|---|---|
| 200 | Sukses |
| 400 | Input tidak valid (teks kosong, audio rusak/terlalu pendek) |
| 413 | Teks > 20.000 karakter (`MAX_TEXT_CHARS`) atau upload > 25 MB |
| 415 | Format berkas tidak didukung |
| 422 | Skema body salah (mis. `takes` > 5) |
| 503 | Engine Laras mati atau referensi belum ada |
| 504 | Engine timeout/gagal |

Contoh uji validasi:

```bash
curl -X POST http://127.0.0.1:8080/tts -H 'content-type: application/json' -d '{"text":"   "}'
# {"ok":false,"error":"Teks kosong"}

curl -X POST http://127.0.0.1:8080/tts -H 'content-type: application/json' -d '{"text":"halo","takes":9}'
# {"detail":[{"type":"less_than_equal",...}]}
```
