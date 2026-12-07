# Private Indonesian AI Voice TTS

Server TTS Bahasa Indonesia yang berjalan **lokal** di Termux Ubuntu (ARM64), memakai
rekaman suara sendiri sebagai referensi (voice cloning), tanpa API berbayar dan tanpa
cloud. Aplikasi Android terhubung lewat `http://127.0.0.1:8080`.

Engine: **[Laras](https://github.com/Urdemonlord/laras-tts) v0.2.1** (Rust + ONNX Runtime,
CPU-only) dengan bobot `anak10thn/pocket-tts-indonesian` (CC-BY-4.0).

Repo: [github.com/arifstia/text-to-speech-tts-android](https://github.com/arifstia/text-to-speech-tts-android)
· APK siap pasang ada di [Releases](https://github.com/arifstia/text-to-speech-tts-android/releases).

---

## Status proyek

| Bagian | Status |
|---|---|
| Engine Laras arm64 | ✅ jalan (binary resmi dari image GHCR, tanpa Docker) |
| Model ONNX 157 MB | ✅ terunduh & terverifikasi sha256 |
| Voice cloning dari `suara saya.mp3` | ✅ aktif (15,25 s → 24 kHz mono) |
| REST API FastAPI di `127.0.0.1:8080` | ✅ semua endpoint diuji |
| Streaming per kalimat | ✅ TTFB 0,61 s dari total 12,2 s |
| Script start/stop/restart/status/logs | ✅ diuji |
| Aplikasi Android | 🧱 struktur + kode siap; belum dikompilasi (butuh Android SDK/Gradle) |

Tidak ada endpoint palsu: setiap endpoint di bawah sudah dipanggil dengan curl pada
perangkat ini dan hasilnya diperiksa (durasi, format, loudness).

---

## Arsitektur

```
Aplikasi Android / curl
        │  HTTP
        ▼
┌──────────────────────────────────────────────┐
│ FastAPI gateway  127.0.0.1:8080              │
│  /health /settings /tts /tts/stream          │
│  /tts/job (progres + batal)                  │
│  /voice/reference /history /audio/{id}       │
│  /audio/{id}?format=mp3 · DELETE /audio/{id} │
│  validasi input · simpan riwayat · ganti suara│
└──────────────┬───────────────────────────────┘
               │ HTTP internal
               ▼
┌──────────────────────────────────────────────┐
│ Laras engine  127.0.0.1:18080                │
│  Rust + ONNX Runtime (CPU, 1 worker)         │
│  normalizer angka Indonesia · chunking       │
│  cache WAV · loudness −18 LUFS               │
└──────────────┬───────────────────────────────┘
               │
     models/*.onnx (157 MB) + ref/current.wav
               │
            ffmpeg (konversi referensi)
```

Kenapa ada dua proses? Laras adalah engine-nya (tidak diganti). Laras tidak punya
endpoint `/settings` dan `/voice/reference` yang diminta spesifikasi, dan menolak
request yang tidak valid dengan pesan internal. Gateway FastAPI kecil (67 MB RAM)
menambal itu semua tanpa menyentuh engine.

---

## Ekspresi & prosodi (gaya bicara)

Laras sendiri **tidak** punya emosi, SSML, pitch, atau rate control — lihat
bagian batasan. Gateway menambal dengan lapisan prosodi (`api/prosody.py`):
teks dipecah per kalimat, tiap kalimat disintesis, lalu tempo/pitch diatur
dengan rubberband (formant dipertahankan), jeda disisipkan sesuai tanda baca,
dan loudness disamakan. Model dan referensi suara tidak berubah.

Gaya: `natural`, `sad`, `happy`, `curious`, `serious`, `dramatic`, `calm`.
Kontrol: `emotion`, `speed` (0,7–1,3), `expressiveness` (0–1), `pause_scale`
(0,5–2,0), `naturalness` (0–1), `context_pauses`, `intonation`.
Preset narasi siap pakai (`story_preset`): `natural_story`,
`emotional_story`, `dramatic_story`, `casual_conversation`.

**Default sekarang `prosody=false`** (satu lintasan engine), karena hasil
pendengaran pengguna menilai itu paling natural. Semua kontrol di atas tetap
tersedia: kirim `"prosody":true` untuk mengaktifkan jeda kontekstual dan
intonasi. Di aplikasi ada sakelar **Prosodi ekspresif**.

Jeda tidak lagi hanya dari tanda baca. Gateway melihat konteks:

| Konteks | Efek |
|---|---|
| koma / titik dua | jeda pendek (170–270 ms) |
| titik | jeda sedang (400 ms) |
| tanda tanya | jeda 540 ms + kontur naik di ekor |
| kalimat pendek setelah pernyataan ("Aneh, bukan?") | jeda tambahan sebelum & sesudah |
| pembuka belokan ("Lalu", "Namun", "Padahal") | napas 140 ms sebelum kalimat |
| elipsis di tengah cerita | jeda 300 ms yang *ditahan*, bukan berhenti |
| akhir paragraf / akhir cerita | 640 / 760 ms |
| kata penekanan ("justru", "ternyata", "bayangkan") | tempo −3%, napas +90 ms, +0,9 dB |

Ada pembatas anggaran: total jeda tidak boleh >30% durasi, supaya narasi tidak
terputus-putus.

### Hasil A/B (satu teks, 167 kata, `takes=3`)

| Versi | Durasi | Kata/detik | Jeda ≥350 ms | Ekor tanya* |
|---|---|---|---|---|
| A. lama (tanpa prosodi) | 62,0 s | 2,69 | 18 | −6,7 st (jatuh) |
| B. jeda kontekstual saja | 74,7 s | 2,24 | 27 | −6,7 st (jatuh) |
| C. intonasi saja | 66,7 s | 2,50 | 28 | naik |
| D. lengkap `natural_story` | 74,0 s | 2,26 | 27 | +2,4 st (naik) |
| E. lengkap `dramatic_story` | 84,6 s | 1,97 | 28 | +1,4 st (naik) |

\* diukur pada kalimat "Mengapa hanya jam itu yang masih bergerak?" — selisih
F0 120 ms terakhir terhadap tubuh kalimat. Pada versi lama pertanyaan justru
**turun** 6,7 semitone (terdengar seperti pernyataan). `curious` mencapai
+4,7 st. `sad`/`calm` sengaja tetap datar-rendah.

Karakter suara tetap (F0 tubuh 149–154 Hz di semua versi). Yang berubah: ritme,
jeda, kontur ekor, dan dinamika. Durasi bertambah karena jeda, bukan karena
tempo diperlambat paksa.

**Batas jujur:** ini bukan emosi asli model. Engine tidak punya representasi
emosi, SSML, pitch, atau rate. "Sedih" = lebih lambat + jeda lebih panjang +
sedikit lebih rendah + EQ redup; bukan model yang memahami kesedihan. Kontur
tanya dibentuk dengan menggeser pitch bertahap di 0,3–0,6 detik terakhir
(rubberband, formant dipertahankan), bukan kontur penuh per fonem. Penekanan
kata bersifat per kalimat (heuristik daftar kata), bukan per suku kata.

## Kejernihan audio (preset)

Pengukuran menunjukkan sumber "kasar/berbutir" **bukan** rekaman referensi dan
bukan resampling gateway:

| Pita (relatif 1–2 kHz) | Referensi kamu | Hasil engine |
|---|---|---|
| 3–4 kHz | −10,9 dB | −16,4 dB |
| 6–7 kHz | −13,0 dB | −10,7 dB |
| 8–9 kHz | −14,5 dB | −37,1 dB |

Artinya: codec Mimi berhenti tajam di ~8 kHz, ada tonjolan 2–3 dB di 6–7 kHz
(desis/berbutir), dan pita 3–4 kHz 5,5 dB lebih lemah dari referensi
(konsonan kurang tegas). Objek yang diperbaiki karena itu tiga hal terukur:
sedikit presence, potong desis, dan batas pita di tepi codec — bukan menaikkan
sample rate atau menambah "kehangatan" palsu.

Preset (`audio_preset`):

| Preset | Isi | Efek terukur (desis/vokal) |
|---|---|---|
| `original` | tanpa proses (bit-identik) | +0,6 dB |
| `natural` (default) | +1 dB @3,2k, −2 dB @6,6k, LP 7,8k | −3,0 dB |
| `clear` | +2 dB @3,2k, −3 dB @6,6k, LP 7,6k, denoise >4,5k | −4,7 dB |
| `soft` | +1,5 dB @3,2k, −2,5 dB @6,6k, shelf −1,5 dB, LP 7,2k, denoise | −5,4 dB |

Referensi pengguna sendiri berada di sekitar −3,5 dB, jadi `natural` paling
dekat dengan karakter asli. Pada kalimat yang penuh huruf "s", `original`
+6,6 dB → `natural` +3,1 dB → `clear` +1,5 dB.

`output_sr=48000` memakai soxr (transparan) supaya pemutar Android tidak
melakukan resampling 24 kHz sendiri. Ini bukan klaim "lebih jernih", hanya
jalur pemutaran yang lebih aman; default tetap 24 kHz.

## Teks panjang (dan bug penyambungan engine)

Engine Laras 0.2.1 memecah teks >20 kata, tetapi fungsi sambungnya menghasilkan
berkas lebih pendek dari durasi yang dilaporkan: narasi 167 kata dilaporkan
61,84 s, berkas nyata 30,00 s. Separuh teks hilang tanpa error.

Gateway sekarang memecah sendiri (<=20 kata per potongan), menyintesis tiap
potongan, lalu menyambung PCM dengan header yang benar: jeda 200 ms antarkalimat
dan 500 ms antarparagraf. Hasil uji narasi 167 kata: **61,92 s**, −18,4 LUFS,
puncak −1,0 dBFS, dan kalimat pertama/terakhir terbukti byte-identik dengan
potongan aslinya.

## Hasil pengukuran di perangkat ini

Perangkat: Termux Ubuntu 26.04 proot, ARM64, 7 core, RAM 10 GB.

| Uji | Hasil |
|---|---|
| Sintesis 3,76 s audio, `takes=1` | 3,75 s (≈1,0× realtime) |
| Sintesis 3,04 s audio, `takes=3` | 4,35 s |
| Sintesis 9,04 s audio, `takes=3` | 16,28 s |
| Request identik (cache) | 0,07 s, audio bit-identik |
| Streaming 15,7 s audio (4 kalimat) | byte pertama 0,61 s, total 12,2 s |
| RAM engine (puncak) | 1.869 MB |
| RAM gateway | 67 MB |

Model dimuat < 3 detik. Suara hasil normalisasi ada di −17 sampai −18 LUFS,
puncak −1,5 dBFS (tidak perlu dikeraskan lagi di pemutar).

---

## Struktur folder

```
laras-tts-server/
├── start.sh stop.sh restart.sh status.sh logs.sh   # pengelola server
├── bin/laras                    # engine (binary arm64 resmi)
├── models/                      # 9 berkas ONNX (157 MB, tidak di-commit)
├── ref/                         # rekaman referensi + current.txt
├── cache/                       # cache WAV engine
├── data/
│   ├── output/                  # hasil TTS (untuk riwayat aplikasi)
│   ├── history.jsonl            # metadata riwayat
│   └── samples/                 # contoh hasil untuk didengarkan
├── api/server.py                # gateway FastAPI
├── scripts/
│   ├── env.sh                   # konfigurasi bersama
│   ├── install.sh               # instalasi ulang dari nol (idempoten)
│   ├── download-models.sh       # unduh + verifikasi sha256 model
│   ├── fetch-binary.py          # ambil binary arm64 dari GHCR (tanpa Docker)
│   ├── set-voice.sh             # ganti referensi via CLI
│   ├── start.sh stop.sh restart.sh status.sh logs.sh autostart.sh
├── android/                     # proyek Android (Kotlin + Compose)
├── logs/                        # engine.log, api.log
└── run/                         # PID file
```

---

## Instalasi

Sudah terpasang di mesin ini. Untuk memasang ulang dari nol:

```bash
cd ~/laras-tts-server
./scripts/install.sh --voice "/storage/emulated/0/konten/my voice/suara saya.mp3"
```

`install.sh` hanya memasang yang belum ada (ffmpeg, venv, binary, model) dan
memverifikasi sha256 setiap berkas model. Tidak memakai Docker, systemd, atau GPU.

Yang dilakukan manual (kalau ingin paham):

1. `python3 scripts/fetch-binary.py` — menarik layer `linux/arm64` dari
   `ghcr.io/urdemonlord/laras-tts:0.2.1` dan mengekstrak `/usr/local/bin/laras`
   (26,5 MB, tertaut dinamis ke glibc ≥ 2.38; Ubuntu 26.04 punya 2.43).
2. `scripts/download-models.sh` — mengunduh 9 berkas dari Hugging Face, hash dicek.
3. `python3 -m venv .venv && .venv/bin/pip install fastapi uvicorn[standard] python-multipart httpx`.

> Binary diambil dari image CI resmi karena build dari sumber butuh Rust ≥ 1.92 +
> ONNX Runtime statis untuk aarch64 — makan >1 GB RAM saat link dan berisiko OOM
> di perangkat ini. Hasilnya identik dengan rilis yang diuji proyek Laras.

---

## Suara referensi

Rekaman awal sudah dipasang:

```
/storage/emulated/0/konten/my voice/suara saya.mp3
  → ref/reference-140d0fcb1f9a.wav  (15,25 s, 24 kHz mono, 732 KB)
```

Aturan praktis:

- Ideal **10–15 detik** tanpa musik latar. Lebih dari 15 detik dipotong otomatis
  (model rusak kalau referensi terlalu panjang).
- MP3/WAV/M4A/OGG/FLAC diterima; dikonversi ke WAV 24 kHz mono.
- Satu referensi aktif disimpan di `ref/current.txt`.

Ganti lewat CLI:

```bash
./scripts/set-voice.sh "/path/rekaman-baru.mp3"
```

Atau lewat API (tanpa restart, tanpa upload ke mana pun):

```bash
curl -X POST http://127.0.0.1:8080/voice/reference \
  -F "file=@/path/rekaman-baru.wav"
```

Kalau file tidak ada, server menolak dengan pesan jelas — tidak ada file contoh
palsu yang dibuat.

---

## Menjalankan server

```bash
./start.sh      # nyalakan engine + API (latar belakang, tidak mengunci terminal)
./status.sh     # PID, alamat, health, RAM
./logs.sh       # 40 baris terakhir; ./logs.sh -f untuk mengikuti
./stop.sh       # hentikan hanya proses Laras/API (OpenCode tidak disentuh)
./restart.sh
```

Server berjalan di sesi terpisah dari OpenCode. `stop.sh` memeriksa `/proc/PID/cmdline`
sebelum membunuh, jadi tidak mungkin salah membunuh proses OpenCode atau PID yang
dipakai ulang.

Log: `logs/engine.log`, `logs/api.log`.

### Nyalakan otomatis

`scripts/autostart.sh` menyalakan server hanya kalau belum hidup (aman dipanggil
berulang). Skrip ini dipanggil otomatis saat terminal Ubuntu dibuka — lewat
`/root/start-all.sh` yang sudah terpasang di `~/.bashrc` — jadi setelah Termux
ditutup lalu dibuka lagi, server ikut bangun sendiri. Kalau Termux dibiarkan
tertutup, Android mematikan prosesnya; begitulah cara kerjanya.

```bash
./scripts/autostart.sh     # manual, misal dari widget/skrip lain
tail -f logs/autostart.log # catatan kapan dinyalakan
```

Di Termux, autostart juga memasang **wake-lock** (`termux-wake-lock`) supaya
Android tidak membunuh server saat Termux ada di latar belakang. Untuk
mematikannya: `termux-wake-unlock` di Termux.

Saat start, model dimuat di latar belakang (`WARMUP=1`) supaya permintaan
pertama tidak menanggung waktu muat model yang bisa beberapa menit. Matikan
dengan `WARMUP=0 ./start.sh` kalau tidak perlu. Log-nya di `logs/warmup.log`.

---

## API

Dokumentasi interaktif: <http://127.0.0.1:8080/docs> · rincian + contoh:
[`docs/API.md`](docs/API.md).

Ringkas:

```bash
# status
curl http://127.0.0.1:8080/health

# sintesis -> WAV
curl -X POST http://127.0.0.1:8080/tts \
  -H 'content-type: application/json' \
  -d '{"text":"Halo, ini suara saya sendiri.","takes":3}' -o hasil.wav

# streaming PCM (byte pertama cepat)
curl -sN -X POST 'http://127.0.0.1:8080/tts/stream?fmt=pcm' \
  -H 'content-type: application/json' \
  -d '{"text":"Kalimat satu. Kalimat dua."}' \
  | ffplay -f s16le -ar 24000 -ac 1 -

# konfigurasi
curl http://127.0.0.1:8080/settings
```

Batas: teks ≤ 20.000 karakter (bisa diubah lewat `MAX_TEXT_CHARS`), `takes` 1–5,
upload referensi ≤ 25 MB. Teks panjang otomatis dipecah engine dan disambung
gateway, jadi aman untuk naskah video/cerita panjang.

Satu permintaan selalu menghasilkan **satu berkas audio** — `takes` hanya
menentukan berapa kali engine mencoba lalu memilih yang terbaik. Permintaan yang
persis sama dalam 10 menit dipakai ulang (`x-cache: dedupe`, atur lewat
`DEDUPE_WINDOW`), jadi Generate berulang tidak menumpuk berkas.
Semua error berbentuk `{"ok": false, "error": "..."}`.

---

## Aplikasi Android

Proyek ada di [`android/`](android/README.md): Kotlin + Jetpack Compose, memakai
OkHttp ke `http://127.0.0.1:8080`.

Fitur yang sudah ditulis di kode: input teks, Generate, Play/Stop, pilih rekaman
referensi dari penyimpanan, simpan hasil ke Downloads, dan daftar riwayat (putar
ulang). `usesCleartextTraffic="true"` karena server lokal memakai HTTP.

Belum dikompilasi di sini karena Android SDK/Gradle tidak tersedia di Termux —
jalankan `./gradlew assembleDebug` dari Android Studio di komputer, atau
`gradle assembleDebug` bila Gradle + SDK sudah dipasang.

Catatan jaringan: aplikasi Android biasa dan Termux berada di loopback yang sama,
jadi `127.0.0.1:8080` bisa diakses dari aplikasi. Kalau perangkat/ROM memblokir,
lihat bagian troubleshooting.

---

## Troubleshooting

| Gejala | Penyebab & solusi |
|---|---|
| `engine tidak menjawab /health` | Lihat `logs/engine.log`. Biasanya model tidak lengkap → `./scripts/download-models.sh --cek`. |
| `Rekaman referensi belum ada` | `./scripts/set-voice.sh /path/suara.mp3` atau upload via API. |
| Sintesis lambat >30 s | `takes=1`; tutup aplikasi berat lain. RAM tersedia harus >2 GB. |
| Hasil terpotong di ~16 s | Teks harus dipecah per kalimat; `CHUNK=1` bawaan sudah melakukan itu. |
| Artikulasi aneh pada kata tertentu | Batas kosakata model (4.000 token). Naikkan `takes` ke 3–5. |
| Port 8080 dipakai proses lain | `./status.sh`; hentikan proses itu atau set `API_PORT`. |
| Aplikasi Android tidak bisa konek | Pastikan Termux masih hidup (Android bisa mematikan Termux di background — matikan battery optimization), lalu cek `curl http://127.0.0.1:8080/health` di dalam Termux. |
| RAM habis saat sintesis | `MAX_CONCURRENT=1` (bawaan) mencegah sintesis paralel; jangan jalankan dua instance. |

---

## Keamanan

- Bind hanya `127.0.0.1` (engine di 18080, API di 8080). Tidak terekspos ke internet.
- Tidak ada API key, tidak ada telemetri, tidak ada panggilan keluar saat sintesis.
- Rekaman referensi hanya disimpan di `ref/` lokal.
- Validasi: ukuran teks, jumlah take, tipe & durasi audio, ukuran upload, nama file
  audio (regex) untuk mencegah path traversal.
- Jangan ubah `BIND` ke `0.0.0.0` tanpa token/proxy — engine default-nya tanpa autentikasi.

---

## Batasan engine (jujur)

Dari dokumentasi Laras, terukur: referensi >15 detik merusak output (dipotong otomatis),
teks panjang harus di-chunk, dan artikulasi gugus konsonan tertentu (mis. "kloning")
adalah batas model, bukan bug konfigurasi. Kecepatan bicara mengikuti tempo referensi.
Ini bukan ElevenLabs; kualitasnya bagus untuk pemakaian pribadi, bukan produksi komersial
tanpa penyuntingan.

Batas kejernihan: decoder Mimi hanya menyimpan pita sampai ~8 kHz dan membawa
tekstur noise khas codec neural berbitrate rendah. Preset `natural`/`clear`
mengurangi desis dan menebalkan konsonan, tapi tidak bisa menciptakan detail
8–12 kHz yang memang tidak pernah dihasilkan model. Mengganti model (mis. model
non-int8 atau codec lain) adalah satu-satunya jalan kalau batas ini masih
terasa; itu keputusan terpisah karena mengubah karakter suara dan kebutuhan RAM.

---

## Lisensi & atribusi

- Kode Laras: MIT OR Apache-2.0 — <https://github.com/Urdemonlord/laras-tts>
- Bobot Pocket TTS Indonesian oleh **anak10thn**, **CC-BY-4.0** —
  <https://huggingface.co/anak10thn/pocket-tts-indonesian>
- Pocket TTS (Kyutai): kode MIT, bobot CC-BY-4.0
- Whisper (OpenAI, MIT) / faster-whisper (SYSTRAN, MIT) untuk skoring WER
- Rekaman suara: milik pengguna, tidak disebarkan.

Pakai hanya suara sendiri atau suara yang kamu punya izinnya.
