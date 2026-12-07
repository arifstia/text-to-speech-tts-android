#!/usr/bin/env bash
# Ganti rekaman referensi dari command line.
#   ./scripts/set-voice.sh "/storage/emulated/0/konten/my voice/suara saya.mp3"
source "$(dirname "$0")/env.sh"

catatan() { printf '\033[36m[laras]\033[0m %s\n' "$*"; }
galat()   { printf '\033[31m[laras]\033[0m %s\n' "$*" >&2; }

MASUK="${1:-}"
[ -n "$MASUK" ] || { echo "pakai: $0 /path/rekaman.mp3"; exit 2; }
[ -f "$MASUK" ] || { galat "berkas tidak ada: $MASUK"; exit 1; }
command -v ffmpeg >/dev/null || { galat "ffmpeg belum terpasang"; exit 1; }

dur=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$MASUK" 2>/dev/null || echo 0)
python3 -c "import sys; d=float('${dur:-0}'); sys.exit(0 if d>=3 else 1)" \
  || { galat "rekaman terlalu pendek (${dur}s). Butuh 10-15 detik."; exit 1; }
if python3 -c "import sys; sys.exit(0 if float('${dur:-0}')>15 else 1)"; then
  catatan "peringatan: rekaman ${dur}s, engine akan memotong ke 15 detik pertama."
fi

SHA=$(sha256sum "$MASUK" | cut -c1-12)
TARGET="$LARAS_BASE/ref/reference-$SHA.wav"
SUF="${MASUK##*.}"; SUF="${SUF,,}"
case "$SUF" in mp3|wav|m4a|ogg|oga|flac|aac|opus) cp -f "$MASUK" "$LARAS_BASE/ref/sumber-asli.$SUF" 2>/dev/null || true ;; esac
if ! ffmpeg -y -v error -i "$MASUK" -vn -ac 1 -ar 24000 -c:a pcm_s16le "$TARGET"; then
  galat "gagal mengonversi audio (format tidak didukung?)"; exit 1
fi
echo "$TARGET" > "$LARAS_BASE/ref/current.txt"
ln -sf "$(basename "$TARGET")" "$LARAS_BASE/ref/current.wav"

# simpan maksimal 5 referensi
ls -1t "$LARAS_BASE"/ref/reference-*.wav 2>/dev/null | tail -n +6 | xargs -r rm -f

catatan "referensi aktif: $TARGET (${dur}s → 24 kHz mono)"
if pid_alive "$API_PID"; then
  catatan "server berjalan; permintaan /tts berikutnya otomatis memakai suara ini."
else
  catatan "server belum berjalan. Jalankan ./start.sh"
fi
