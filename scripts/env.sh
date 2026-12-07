#!/usr/bin/env bash
# Konfigurasi bersama untuk semua skrip. Di-source, bukan dijalankan.
set -euo pipefail

export LARAS_BASE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# --- alamat ---
export BIND="127.0.0.1"          # hanya loopback, jangan diubah kecuali paham risikonya
export API_PORT="${API_PORT:-8080}"      # port yang dipakai aplikasi Android
export ENGINE_PORT="${ENGINE_PORT:-18080}" # port internal engine Laras

# --- engine ---
export MODELS_DIR="${MODELS_DIR:-$LARAS_BASE/models}"
export REF_WAV="${REF_WAV:-$LARAS_BASE/ref/current.wav}"
export CACHE_DIR="${CACHE_DIR:-$LARAS_BASE/cache}"
export LARAS_LANG="id"
export TAKES="${TAKES:-3}"       # 1 = cepat; 3 = kualitas terbaik
export TEMP="${TEMP:-0.1}"
export EOS="${EOS:--4.0}"
export CHUNK="${CHUNK:-1}"
export MAX_CONCURRENT="${MAX_CONCURRENT:-1}"
export REQUEST_TIMEOUT="${REQUEST_TIMEOUT:-300}"
export RAYON_NUM_THREADS="${RAYON_NUM_THREADS:-}" # kosong = pakai semua core

# --- gateway API ---
export PORT="$ENGINE_PORT"   # dibaca binary Laras
export ENGINE_URL="http://$BIND:$ENGINE_PORT"
export MAX_TEXT_CHARS="${MAX_TEXT_CHARS:-20000}"  # ~18 menit audio per permintaan
export MAX_UPLOAD_MB="${MAX_UPLOAD_MB:-25}"
export MAX_HISTORY_FILES="${MAX_HISTORY_FILES:-200}"
export AUDIO_PRESET="${AUDIO_PRESET:-natural}"  # original|natural|clear|soft
export PROSODY="${PROSODY:-0}"            # 1 = aktifkan jeda kontekstual + intonasi
export WARMUP="${WARMUP:-1}"              # 1 = muat model di latar belakang saat start

# --- berkas proses & log ---
export RUN_DIR="$LARAS_BASE/run"
export LOG_DIR="$LARAS_BASE/logs"
export ENGINE_PID="$RUN_DIR/engine.pid"
export API_PID="$RUN_DIR/api.pid"
mkdir -p "$RUN_DIR" "$LOG_DIR" "$CACHE_DIR"

pid_alive() {
  local f="$1" p
  [ -f "$f" ] || return 1
  p="$(cat "$f" 2>/dev/null || true)"
  [ -n "$p" ] && kill -0 "$p" 2>/dev/null
}

port_busy() {
  local port="$1"
  python3 - "$port" <<'PY'
import socket, sys
p = int(sys.argv[1])
s = socket.socket()
s.settimeout(0.4)
try:
    s.connect(("127.0.0.1", p))
    print("busy")
except OSError:
    print("free")
finally:
    s.close()
PY
}

wait_http() {
  local url="$1" batas="${2:-90}" i
  for i in $(seq 1 "$batas"); do
    if curl -fsS --max-time 2 "$url" >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  return 1
}
