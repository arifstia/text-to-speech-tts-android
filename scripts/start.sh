#!/usr/bin/env bash
# Nyalakan engine Laras + gateway API di latar belakang (tidak mengunci terminal).
source "$(dirname "$0")/env.sh"

catatan() { printf '\033[36m[laras]\033[0m %s\n' "$*"; }
galat()   { printf '\033[31m[laras]\033[0m %s\n' "$*" >&2; }

# ---------- cek prasyarat ----------
[ -x "$LARAS_BASE/bin/laras" ] || { galat "bin/laras tidak ada. Jalankan scripts/install.sh"; exit 1; }
[ -x "$LARAS_BASE/.venv/bin/uvicorn" ] || { galat "venv API tidak ada. Jalankan scripts/install.sh"; exit 1; }
command -v ffmpeg >/dev/null || { galat "ffmpeg tidak ditemukan (pkg install ffmpeg)"; exit 1; }
for f in flow_lm_main_int8.onnx mimi_encoder.onnx mimi_decoder_int8.onnx \
         text_conditioner.onnx flow_lm_flow_int8.onnx tokenizer.model; do
  [ -f "$MODELS_DIR/$f" ] || { galat "model $f belum ada di $MODELS_DIR. Jalankan scripts/download-models.sh"; exit 1; }
done
[ -f "$REF_WAV" ] || { galat "rekaman referensi belum ada: $REF_WAV.
  Letakkan rekaman 10-15 detik lalu:
    ./scripts/set-voice.sh \"/path/suara.mp3\"
  atau lewat API: curl -F file=@suara.mp3 $BIND:$API_PORT/voice/reference"; exit 1; }

# ---------- jangan dobel ----------
if pid_alive "$ENGINE_PID"; then
  catatan "engine sudah berjalan (PID $(cat "$ENGINE_PID")) — tidak distart ulang."
  ENGINE_RUNNING=1
else
  ENGINE_RUNNING=0
fi
if pid_alive "$API_PID"; then
  catatan "API sudah berjalan (PID $(cat "$API_PID")) — tidak distart ulang."
  API_RUNNING=1
else
  API_RUNNING=0
fi
if [ "$ENGINE_RUNNING" = 1 ] && [ "$API_RUNNING" = 1 ]; then
  catatan "server sudah aktif di http://$BIND:$API_PORT (tidak ada duplikasi)"
  exit 0
fi

# port dipakai proses lain? hentikan dengan pesan jelas
if [ "$ENGINE_RUNNING" = 0 ] && [ "$(port_busy "$ENGINE_PORT")" = "busy" ]; then
  galat "port $ENGINE_PORT sudah dipakai proses lain. Lihat: ss -ltnp | grep $ENGINE_PORT"; exit 1
fi
if [ "$API_RUNNING" = 0 ] && [ "$(port_busy "$API_PORT")" = "busy" ]; then
  galat "port $API_PORT sudah dipakai proses lain. Matikan dulu atau ganti API_PORT."; exit 1
fi

# ---------- start engine ----------
if [ "$ENGINE_RUNNING" = 0 ]; then
  catatan "menyalakan engine Laras di $BIND:$ENGINE_PORT …"
  cd "$LARAS_BASE"
  setsid nohup ./bin/laras > "$LOG_DIR/engine.log" 2>&1 < /dev/null &
  echo $! > "$ENGINE_PID"
  sleep 0.3
  if ! pid_alive "$ENGINE_PID"; then
    galat "engine langsung mati. 20 baris log terakhir:"
    tail -20 "$LOG_DIR/engine.log" >&2
    rm -f "$ENGINE_PID"; exit 1
  fi
  if ! wait_http "http://$BIND:$ENGINE_PORT/health" 90; then
    galat "engine tidak menjawab /health dalam 90 detik. Log: $LOG_DIR/engine.log"
    exit 1
  fi
  catatan "engine siap (PID $(cat "$ENGINE_PID"))"
fi

# ---------- start gateway ----------
if [ "$API_RUNNING" = 0 ]; then
  catatan "menyalakan gateway API FastAPI di $BIND:$API_PORT …"
  cd "$LARAS_BASE"
  setsid nohup .venv/bin/uvicorn api.server:app \
      --host "$BIND" --port "$API_PORT" --workers 1 --log-level info \
      > "$LOG_DIR/api.log" 2>&1 < /dev/null &
  echo $! > "$API_PID"
  sleep 0.3
  if ! pid_alive "$API_PID"; then
    galat "API gagal start. Log:"
    tail -30 "$LOG_DIR/api.log" >&2
    rm -f "$API_PID"; exit 1
  fi
  if ! wait_http "http://$BIND:$API_PORT/health" 60; then
    galat "API tidak menjawab /health dalam 60 detik. Log: $LOG_DIR/api.log"
    exit 1
  fi
  catatan "API siap (PID $(cat "$API_PID"))"
fi

# ---------- pemanasan model ----------
# Request pertama setelah engine menyala memuat model (bisa beberapa menit).
# Lakukan di latar belakang supaya permintaan pertama pengguna tidak menanggungnya.
if [ "${WARMUP:-1}" = "1" ]; then
  catatan "memuat model di latar belakang (WARMUP=0 untuk mematikan)…"
  setsid nohup bash -c "curl -s -m 2400 -X POST http://$BIND:$ENGINE_PORT/tts \
      -H 'Content-Type: application/json' \
      -d '{\"text\":\"Halo, pemanasan model.\",\"voice\":\"$REF_WAV\",\"takes\":1}' \
      -o /dev/null" > "$LOG_DIR/warmup.log" 2>&1 < /dev/null &
fi

echo
catatan "server berjalan"
echo "  API    : http://$BIND:$API_PORT"
echo "  Docs   : http://$BIND:$API_PORT/docs"
echo "  Engine : http://$BIND:$ENGINE_PORT (internal)"
echo "  PID    : engine $(cat "$ENGINE_PID") · api $(cat "$API_PID")"
echo "  Log    : ./logs.sh   (engine.log, api.log)"
