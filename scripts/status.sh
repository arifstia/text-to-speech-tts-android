#!/usr/bin/env bash
# Ringkasan status: PID, alamat, kesehatan engine+API, pemakaian RAM.
source "$(dirname "$0")/env.sh"

info() { printf '\033[36m[laras]\033[0m %s\n' "$*"; }

tampil_proses() {
  local nama="$1" pidfile="$2" pid mem up
  if pid_alive "$pidfile"; then
    pid="$(cat "$pidfile")"
    mem="$(awk '/VmRSS/{printf "%.0f MB", $2/1024}' "/proc/$pid/status" 2>/dev/null || echo "?")"
    up="$(ps -o etime= -p "$pid" 2>/dev/null | tr -d ' ' || echo "?")"
    info "$nama: HIDUP  PID $pid  RAM $mem  uptime $up"
  else
    info "$nama: mati"
  fi
}

tampil_proses "engine Laras" "$ENGINE_PID"
tampil_proses "gateway API " "$API_PID"
echo

if pid_alive "$API_PID"; then
  info "API  : http://$BIND:$API_PORT"
  curl -fsS --max-time 5 "http://$BIND:$API_PORT/health" | python3 -m json.tool 2>/dev/null || info "API tidak menjawab /health"
else
  info "API  : http://$BIND:$API_PORT  (tidak berjalan — jalankan ./start.sh)"
fi
echo
if pid_alive "$ENGINE_PID"; then
  info "engine: http://$BIND:$ENGINE_PORT (internal)"
  curl -fsS --max-time 5 "http://$BIND:$ENGINE_PORT/health" | python3 -m json.tool 2>/dev/null || info "engine tidak menjawab /health"
fi
echo
info "memori sistem:"; free -h | sed -n '1,2p'
info "log: $LOG_DIR/engine.log , $LOG_DIR/api.log"
