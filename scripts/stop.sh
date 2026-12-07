#!/usr/bin/env bash
# Hentikan HANYA proses Laras + gateway yang kita catat di run/*.pid.
# Proses lain (termasuk OpenCode) tidak disentuh.
source "$(dirname "$0")/env.sh"

catatan() { printf '\033[36m[laras]\033[0m %s\n' "$*"; }

hentikan() {
  local nama="$1" pidfile="$2" pola="$3" pid i
  [ -f "$pidfile" ] || { catatan "$nama: tidak ada PID file (sudah mati?)."; return 0; }
  pid="$(cat "$pidfile" 2>/dev/null || true)"
  if [ -z "$pid" ] || ! kill -0 "$pid" 2>/dev/null; then
    catatan "$nama: proses $pid tidak hidup, bersihkan PID file."
    rm -f "$pidfile"; return 0
  fi
  # Lapisan pengaman: pastikan PID ini memang proses kita, bukan PID yang dipakai ulang.
  if ! tr '\0' ' ' < "/proc/$pid/cmdline" 2>/dev/null | grep -q "$pola"; then
    catatan "$nama: PID $pid bukan $nama (cmdline: $(tr '\0' ' ' < /proc/$pid/cmdline 2>/dev/null | cut -c1-80)). PID file dibersihkan tanpa membunuh proses."
    rm -f "$pidfile"; return 0
  fi
  catatan "$nama: menghentikan PID $pid …"
  kill -TERM -- "-$pid" 2>/dev/null || kill -TERM "$pid" 2>/dev/null
  for i in $(seq 1 40); do
    kill -0 "$pid" 2>/dev/null || break
    sleep 0.25
  done
  if kill -0 "$pid" 2>/dev/null; then
    catatan "$nama: masih hidup, kirim SIGKILL."
    kill -KILL -- "-$pid" 2>/dev/null || kill -KILL "$pid" 2>/dev/null
    sleep 0.5
  fi
  rm -f "$pidfile"
  catatan "$nama: berhenti."
}

hentikan "gateway API" "$API_PID" "uvicorn"
hentikan "engine Laras" "$ENGINE_PID" "bin/laras"

# bersihkan lock cache sementara bila ada
rm -f "$RUN_DIR"/*.lock 2>/dev/null || true
catatan "selesai."
