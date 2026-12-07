#!/usr/bin/env bash
# Lihat log. Tanpa argumen: 40 baris terakhir dari kedua log.
#   ./logs.sh            # ringkas
#   ./logs.sh -f         # ikuti (Ctrl+C untuk keluar, server tetap jalan)
#   ./logs.sh api        # hanya gateway
#   ./logs.sh engine     # hanya engine
source "$(dirname "$0")/env.sh"

MODE="ringkas"; IKUTI=0
case "${1:-}" in
  -f|--follow) IKUTI=1 ;;
  api|engine) MODE="$1" ;;
  "" ) ;;
  *) echo "pakai: ./logs.sh [-f] [api|engine]"; exit 2 ;;
esac
[ "${2:-}" = "-f" ] && IKUTI=1

tampil() {
  echo "===== $1 ($2) ====="
  if [ "$IKUTI" = 1 ]; then
    tail -n 40 -F "$2"
  else
    tail -n 40 "$2" 2>/dev/null || echo "(belum ada log)"
  fi
}

if [ "$MODE" = "ringkas" ]; then
  if [ "$IKUTI" = 1 ]; then
    # ikuti keduanya sekaligus
    tail -n 20 -F "$LOG_DIR/api.log" "$LOG_DIR/engine.log" 2>/dev/null
  else
    tampil "gateway API" "$LOG_DIR/api.log"; echo
    tampil "engine Laras" "$LOG_DIR/engine.log"
  fi
else
  tampil "$MODE" "$LOG_DIR/$MODE.log"
fi
