#!/usr/bin/env bash
# Restart bersih: stop dulu (hanya proses kita), lalu start.
source "$(dirname "$0")/env.sh"
"$LARAS_BASE/scripts/stop.sh" || true
exec "$LARAS_BASE/scripts/start.sh"
