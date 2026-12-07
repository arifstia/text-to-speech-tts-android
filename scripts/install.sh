#!/usr/bin/env bash
# Instalasi ulang dari nol (idempoten). Tidak butuh Docker.
#   ./scripts/install.sh [--voice "/path/suara.mp3"]
set -euo pipefail
source "$(dirname "$0")/env.sh"

catatan() { printf '\033[36m[laras]\033[0m %s\n' "$*"; }
galat()   { printf '\033[31m[laras]\033[0m %s\n' "$*" >&2; }

VOICE=""
while [ $# -gt 0 ]; do
  case "$1" in
    --voice) VOICE="${2:?}"; shift 2 ;;
    *) echo "argumen: --voice /path/suara.mp3"; exit 2 ;;
  esac
done

# 1) arsitektur
ARCH="$(uname -m)"
[ "$ARCH" = "aarch64" ] || { galat "proyek ini untuk aarch64, terdeteksi $ARCH"; exit 1; }
catatan "arsitektur $ARCH OK · RAM tersedia: $(free -h | awk '/Mem:/{print $7}')"

# 2) paket sistem (hanya kalau belum ada)
BUTUH=()
command -v ffmpeg  >/dev/null || BUTUH+=(ffmpeg)
command -v ffprobe >/dev/null || BUTUH+=(ffmpeg)
command -v curl    >/dev/null || BUTUH+=(curl)
command -v python3 >/dev/null || BUTUH+=(python3)
if [ "${#BUTUH[@]}" -gt 0 ]; then
  catatan "memasang paket: ${BUTUH[*]}"
  apt-get update -qq && apt-get install -y --no-install-recommends "${BUTUH[@]}"
else
  catatan "ffmpeg, curl, python3 sudah tersedia — tidak dipasang ulang."
fi

# 3) venv API
if [ ! -x "$LARAS_BASE/.venv/bin/uvicorn" ]; then
  catatan "membuat venv API …"
  if command -v uv >/dev/null; then
    uv venv --python 3.14 "$LARAS_BASE/.venv"
    uv pip install --python "$LARAS_BASE/.venv/bin/python" fastapi "uvicorn[standard]" python-multipart httpx
  else
    python3 -m venv "$LARAS_BASE/.venv"
    "$LARAS_BASE/.venv/bin/pip" install -q --upgrade pip
    "$LARAS_BASE/.venv/bin/pip" install -q fastapi "uvicorn[standard]" python-multipart httpx
  fi
else
  catatan "venv API sudah ada — dilewati."
fi

# 4) binary engine
if [ -x "$LARAS_BASE/bin/laras" ]; then
  catatan "binary engine sudah ada — dilewati."
else
  catatan "mengunduh binary Laras arm64 dari GHCR …"
  python3 "$LARAS_BASE/scripts/fetch-binary.py"
fi

# 5) model
catatan "memeriksa model ONNX …"
"$LARAS_BASE/scripts/download-models.sh" --cek || "$LARAS_BASE/scripts/download-models.sh"

# 6) referensi suara
if [ -n "$VOICE" ]; then
  "$LARAS_BASE/scripts/set-voice.sh" "$VOICE"
elif [ ! -e "$REF_WAV" ]; then
  galat "referensi belum ada. Jalankan: ./scripts/set-voice.sh /path/suara.mp3"
  exit 1
fi

catatan "instalasi selesai. Jalankan: ./start.sh"
