#!/usr/bin/env bash
# Nyalakan server Laras kalau belum hidup. Aman dipanggil berulang kali
# (dipakai dari ~/.bashrc / start-all.sh saat terminal Ubuntu dibuka).
set -u

BASE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$BASE/scripts/env.sh"

LOG_DIR="$BASE/logs"
LOG="$LOG_DIR/autostart.log"
LOCK="$BASE/run/autostart.lock"
mkdir -p "$LOG_DIR" "$BASE/run"

catat() { printf '%s %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >> "$LOG"; }

# Cegah dua proses autostart berjalan bersamaan (mis. dua terminal dibuka).
exec 9>"$LOCK"
flock -n 9 || exit 0

hidup() {
  curl -s -m 3 "http://$BIND:$API_PORT/health" 2>/dev/null | grep -q '"ok":[[:space:]]*true'
}

if hidup; then
  catat "sudah hidup (port $API_PORT)"
  exit 0
fi

# Termux dimatikan Android kalau tidak ada wake-lock. Coba pasang kalau tersedia.
WAKE="/data/data/com.termux/files/usr/bin/termux-wake-lock"
if [ -x "$WAKE" ]; then
  "$WAKE" >/dev/null 2>&1 && catat "wake-lock aktif" || true
fi

catat "belum hidup -> start.sh"
"$BASE/scripts/start.sh" >> "$LOG" 2>&1

if hidup; then
  catat "siap di http://$BIND:$API_PORT"
  exit 0
fi

catat "GAGAL start; cek logs/engine.log dan logs/api.log"
exit 1
