"""
Gateway REST API untuk Laras TTS (engine tetap Laras, bukan diganti).

Laras berjalan di 127.0.0.1:18080 (internal). Gateway ini yang menghadap
aplikasi Android di 127.0.0.1:8080 dan menambahkan:
  - GET  /health
  - POST /tts
  - POST /tts/stream
  - GET  /settings
  - POST /voice/reference
  - GET  /history, GET /audio/{nama}   (untuk aplikasi Android)

Semua proses lokal. Tidak ada panggilan ke layanan eksternal.
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import os
import re
import subprocess
import threading
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Optional

import httpx
from fastapi import FastAPI, File, HTTPException, Query, Request, UploadFile
from fastapi.responses import FileResponse, JSONResponse, Response, StreamingResponse
from pydantic import BaseModel, Field

from . import audiofx, longform, prosody

BASE = Path(__file__).resolve().parent.parent
MODELS_DIR = Path(os.environ.get("MODELS_DIR", BASE / "models"))
REF_DIR = Path(os.environ.get("REF_DIR", BASE / "ref"))
OUT_DIR = Path(os.environ.get("OUT_DIR", BASE / "data" / "output"))
HISTORY = Path(os.environ.get("HISTORY_FILE", BASE / "data" / "history.jsonl"))
UPLOAD_TMP = Path(os.environ.get("UPLOAD_DIR", BASE / "uploads"))

ENGINE_URL = os.environ.get("ENGINE_URL", "http://127.0.0.1:18080").rstrip("/")
BIND_HOST = os.environ.get("BIND", "127.0.0.1")
BIND_PORT = int(os.environ.get("API_PORT", "8080"))

MAX_TEXT_CHARS = int(os.environ.get("MAX_TEXT_CHARS", "20000"))
MAX_UPLOAD_MB = int(os.environ.get("MAX_UPLOAD_MB", "25"))
MIN_REF_SECONDS = 3.0
MAX_REF_SECONDS = 60.0
MAX_HISTORY_FILES = int(os.environ.get("MAX_HISTORY_FILES", "200"))
DEFAULT_TAKES = int(os.environ.get("TAKES", "3"))
DEFAULT_REF = Path(os.environ.get("REF_WAV", REF_DIR / "current.wav"))
DEFAULT_EMOTION = os.environ.get("DEFAULT_EMOTION", "natural")
DEFAULT_EXPRESSIVENESS = float(os.environ.get("DEFAULT_EXPRESSIVENESS", "0.7"))
DEFAULT_PROSODY = os.environ.get("PROSODY", "0") == "1"
WORK_DIR = Path(os.environ.get("WORK_DIR", BASE / "data" / "tmp"))

for d in (REF_DIR, OUT_DIR, HISTORY.parent, UPLOAD_TMP, WORK_DIR):
    d.mkdir(parents=True, exist_ok=True)

app = FastAPI(
    title="Private Indonesian AI Voice TTS",
    description="Server TTS Indonesia lokal di Termux Ubuntu ARM64 (engine Laras).",
    version="1.0.0",
)

_history_lock = threading.Lock()
_client: Optional[httpx.AsyncClient] = None


def client() -> httpx.AsyncClient:
    global _client
    if _client is None:
        # timeout panjang: sintesis pertama bisa 10-20 detik di CPU ARM64
        _client = httpx.AsyncClient(timeout=httpx.Timeout(300.0, connect=5.0))
    return _client


# ---------------------------------------------------------------- referensi

def _ref_pointer() -> Path:
    return REF_DIR / "current.txt"


def current_reference() -> Path:
    ptr = _ref_pointer()
    if ptr.exists():
        p = Path(ptr.read_text().strip())
        if p.exists():
            return p
    return DEFAULT_REF


def _probe(path: Path) -> dict:
    try:
        out = subprocess.run(
            ["ffprobe", "-v", "error", "-show_entries",
             "format=duration:stream=codec_type,codec_name,sample_rate,channels",
             "-of", "json", str(path)],
            capture_output=True, text=True, timeout=60,
        )
    except FileNotFoundError:
        raise HTTPException(500, "ffprobe tidak ditemukan (pasang ffmpeg)")
    if out.returncode != 0:
        raise HTTPException(400, f"Berkas audio tidak bisa dibaca: {out.stderr.strip()[:200]}")
    try:
        return json.loads(out.stdout or "{}")
    except json.JSONDecodeError:
        raise HTTPException(400, "Metadata audio tidak valid")


def _has_audio_stream(meta: dict) -> bool:
    return any(s.get("codec_type") == "audio" for s in meta.get("streams", []))


def _duration(meta: dict) -> float:
    try:
        return float(meta.get("format", {}).get("duration", 0.0))
    except (TypeError, ValueError):
        return 0.0


# ---------------------------------------------------------------- riwayat

def _wav_duration(data: bytes) -> Optional[float]:
    """Durasi dari header WAV (fallback saat engine tidak mengirim x-duration)."""
    if len(data) < 44 or data[:4] != b"RIFF":
        return None
    pos, byte_rate, data_size = 12, 0, None
    while pos + 8 <= len(data):
        cid = data[pos:pos + 4]
        size = int.from_bytes(data[pos + 4:pos + 8], "little")
        body = data[pos + 8:pos + 8 + size]
        if cid == b"fmt " and len(body) >= 12:
            byte_rate = int.from_bytes(body[8:12], "little")
        elif cid == b"data":
            data_size = size if 0 < size <= len(body) else len(body)
            break
        pos += 8 + size + (size & 1)
    if byte_rate and data_size:
        return round(data_size / byte_rate, 2)
    return None


def _wav_stream_header() -> bytes:
    """Header WAV dengan ukuran tak diketahui, untuk aliran per kalimat."""
    import struct

    return (b"RIFF" + struct.pack("<I", 0xFFFFFFFF) + b"WAVE"
            + b"fmt " + struct.pack("<IHHIIHH", 16, 1, 1, 24000, 48000, 2, 16)
            + b"data" + struct.pack("<I", 0xFFFFFFFF))


def _record(entry: dict) -> None:
    with _history_lock:
        HISTORY.parent.mkdir(parents=True, exist_ok=True)
        with HISTORY.open("a", encoding="utf-8") as f:
            f.write(json.dumps(entry, ensure_ascii=False) + "\n")


def _mp3_of(wav: Path) -> Path:
    return wav.with_suffix(".mp3")

def _ensure_mp3(wav: Path) -> Path:
    """Konversi WAV hasil sintesis ke MP3 (libmp3lame -q:a 2), di-cache di sampingnya."""
    mp3 = _mp3_of(wav)
    if mp3.exists() and mp3.stat().st_mtime >= wav.stat().st_mtime:
        return mp3
    tmp = mp3.with_suffix(".part.mp3")
    try:
        subprocess.run(
            ["ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
             "-i", str(wav), "-codec:a", "libmp3lame", "-q:a", "2", str(tmp)],
            check=True, capture_output=True, timeout=300,
        )
        tmp.replace(mp3)
    except subprocess.SubprocessError as e:
        raise RuntimeError(f"ffmpeg gagal: {e}") from e
    finally:
        tmp.unlink(missing_ok=True)
    return mp3

def _forget(nama: str) -> None:
    """Hapus semua baris riwayat untuk satu berkas."""
    with _history_lock:
        if not HISTORY.exists():
            return
        keep: list[str] = []
        with HISTORY.open("r", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line:
                    continue
                try:
                    if json.loads(line).get("id") == nama:
                        continue
                except json.JSONDecodeError:
                    pass
                keep.append(line)
        tmp = HISTORY.with_suffix(".jsonl.tmp")
        tmp.write_text("\n".join(keep) + ("\n" if keep else ""), encoding="utf-8")
        tmp.replace(HISTORY)

def _prune_history() -> None:
    files = sorted(OUT_DIR.glob("*.wav"), key=lambda p: p.stat().st_mtime, reverse=True)
    for old in files[MAX_HISTORY_FILES:]:
        for target in (old, _mp3_of(old)):
            try:
                target.unlink()
            except OSError:
                pass


def _history_entries(limit: int) -> list[dict]:
    if not HISTORY.exists():
        return []
    rows: list[dict] = []
    with HISTORY.open("r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                rows.append(json.loads(line))
            except json.JSONDecodeError:
                continue
    return rows[-limit:][::-1]

# ---------------------------------------------------------------- dedupe request
# Permintaan yang persis sama dalam jendela ini mengembalikan berkas yang sudah
# ada, bukan membuat berkas/riwayat baru. Ini mencegah hasil menumpuk saat tombol
# Generate tertekan berkali-kali atau aplikasi mengirim ulang permintaan.
DEDUPE_WINDOW = int(os.environ.get("DEDUPE_WINDOW", "600"))

def _request_key(req: TTSRequest, text: str, voice: Path, takes: int,
                 style: Optional[dict]) -> str:
    try:
        voice_mtime = int(voice.stat().st_mtime)
    except OSError:
        voice_mtime = 0
    payload = {
        "text": text,
        "voice": str(voice),
        "voice_mtime": voice_mtime,
        "takes": takes,
        "prosody": req.prosody,
        "style": style or {},
        "context_pauses": req.context_pauses if req.prosody else None,
        "intonation": req.intonation if req.prosody else None,
        "preset": req.audio_preset,
        "output_sr": req.output_sr,
        "longform": req.longform,
    }
    raw = json.dumps(payload, sort_keys=True, default=str).encode()
    return hashlib.sha1(raw).hexdigest()

def _recent_result(key: str) -> Optional[dict]:
    """Baris riwayat dengan kunci sama yang berkasnya masih ada & masih baru."""
    if DEDUPE_WINDOW <= 0:
        return None
    now = time.time()
    for row in _history_entries(MAX_HISTORY_FILES):
        if row.get("request_key") != key:
            continue
        f = OUT_DIR / str(row.get("id", ""))
        try:
            if f.is_file() and now - f.stat().st_mtime <= DEDUPE_WINDOW:
                return row
        except OSError:
            pass
        return None
    return None

def _result_headers(req: TTSRequest, name: str, dur, wer: str, cache: str,
                    units: int, style: Optional[dict], preset: str) -> dict:
    return {
        "x-duration": str(dur or ""),
        "x-wer": wer,
        "x-cache": cache,
        "x-audio-id": name,
        "x-audio-url": f"/audio/{name}",
        "x-emotion": (style or {}).get("emotion", req.emotion),
        "x-story-preset": req.story_preset or "custom",
        "x-naturalness": str((style or {}).get("naturalness", req.naturalness)),
        "x-prosody": "1" if req.prosody else "0",
        "x-context-pauses": "1" if (req.prosody and req.context_pauses) else "0",
        "x-intonation": "1" if (req.prosody and req.intonation) else "0",
        "x-audio-preset": preset,
        "x-sample-rate": str(req.output_sr),
        "x-units": str(units or 1),
    }


# ---------------------------------------------------------------- model request

class TTSRequest(BaseModel):
    text: str = Field(..., min_length=1, max_length=MAX_TEXT_CHARS)
    takes: Optional[int] = Field(default=None, ge=1, le=5)
    voice: Optional[str] = None
    # --- kontrol prosodi (lihat api/prosody.py untuk batasannya) ---
    emotion: str = DEFAULT_EMOTION
    speed: float = Field(1.0, ge=0.7, le=1.3)
    expressiveness: float = Field(DEFAULT_EXPRESSIVENESS, ge=0.0, le=1.0)
    pause_scale: float = Field(1.0, ge=0.5, le=2.0)
    naturalness: float = Field(0.85, ge=0.0, le=1.0)
    context_pauses: bool = True
    intonation: bool = True
    # Preset narasi tingkat tinggi; nilai yang dikirim eksplisit menang.
    story_preset: str = ""
    prosody: bool = DEFAULT_PROSODY
    # --- kejernihan audio (lihat api/audiofx.py untuk alasan tiap filter) ---
    audio_preset: str = os.environ.get("AUDIO_PRESET", audiofx.DEFAULT)
    output_sr: int = Field(24000, ge=16000, le=48000)
    # Teks >20 kata dipecah gateway (bukan engine) agar tidak terpotong.
    longform: bool = True


def _audio_preset(req: TTSRequest) -> str:
    if req.audio_preset not in audiofx.PRESETS:
        raise HTTPException(
            422, f"audio_preset tidak dikenal. Pilihan: {', '.join(audiofx.PRESETS)}")
    if req.output_sr not in (24000, 48000):
        raise HTTPException(422, "output_sr hanya 24000 atau 48000")
    return req.audio_preset


def _voice_path(req: TTSRequest) -> Path:
    voice = Path(req.voice) if req.voice else current_reference()
    if req.voice and not voice.exists():
        raise HTTPException(400, f"voice tidak ditemukan: {req.voice}")
    if not voice.exists():
        raise HTTPException(503, "Rekaman referensi belum ada. Unggah lewat POST /voice/reference.")
    return voice


def _style(req: TTSRequest) -> dict:
    """Gabungkan story_preset dengan field yang dikirim eksplisit.

    Field yang tidak dikirim klien mengikuti preset; field yang dikirim selalu
    menang. `emotion` dianggap eksplisit hanya bila ada di badan permintaan.
    """
    explicit = req.model_fields_set
    style = {
        "emotion": req.emotion,
        "speed": req.speed,
        "expressiveness": req.expressiveness,
        "pause_scale": req.pause_scale,
        "naturalness": req.naturalness,
    }
    if req.story_preset:
        sp = prosody.STORY_PRESETS.get(req.story_preset)
        if sp is None:
            raise HTTPException(
                422, "story_preset tidak dikenal. Pilihan: "
                     + ", ".join(prosody.STORY_PRESETS))
        for key in style:
            if key not in explicit:
                style[key] = sp[key]
    if style["emotion"] not in prosody.PRESETS:
        raise HTTPException(
            422, f"emotion tidak dikenal. Pilihan: {', '.join(prosody.PRESETS)}")
    return style


def _plan(req: TTSRequest):
    style = _style(req)
    plan = prosody.analyze(
        text=req.text.strip(),
        emotion=style["emotion"],
        speed=style["speed"],
        expressiveness=style["expressiveness"],
        pause_scale=style["pause_scale"],
        naturalness=style["naturalness"],
        context_pauses=req.context_pauses,
        intonation=req.intonation,
    )
    plan.style = style
    return plan


@app.get("/")
def root():
    return {
        "name": "Private Indonesian AI Voice TTS",
        "engine": "laras",
        "docs": "/docs",
        "endpoints": ["/health", "/tts", "/tts/stream", "/settings",
                      "/voice/reference", "/history", "/audio/{nama}",
                      "/audio/{nama}?format=mp3", "DELETE /audio/{nama}"],
    }


@app.get("/health")
async def health():
    engine_ok = False
    engine_info: dict = {}
    try:
        r = await client().get(f"{ENGINE_URL}/health", timeout=5.0)
        if r.status_code == 200:
            engine_info = r.json()
            engine_ok = bool(engine_info.get("ok"))
    except (httpx.HTTPError, ValueError):
        engine_ok = False

    ref = current_reference()
    return {
        "ok": engine_ok,
        "server": "up",
        "engine": "laras",
        "engine_reachable": engine_ok,
        "engine_version": engine_info.get("version"),
        "lang": "id",
        "bind": f"{BIND_HOST}:{BIND_PORT}",
        "max_text_chars": MAX_TEXT_CHARS,
        "reference": str(ref),
        "reference_exists": ref.exists(),
        "models_present": (MODELS_DIR / "flow_lm_main_int8.onnx").exists(),
        "time": datetime.now(timezone.utc).isoformat(),
    }


@app.get("/settings")
def settings():
    ref = current_reference()
    ref_meta = {}
    if ref.exists():
        try:
            m = _probe(ref)
            ref_meta = {"duration_seconds": round(_duration(m), 2), "size_bytes": ref.stat().st_size}
        except HTTPException:
            ref_meta = {"error": "tidak bisa dibaca"}
    return {
        "engine": "laras",
        "engine_url": ENGINE_URL,
        "bind": f"{BIND_HOST}:{BIND_PORT}",
        "language": "id",
        "output_format": "WAV mono PCM16 (24 kHz default, 48 kHz opsional)",
        "takes_default": DEFAULT_TAKES,
        "max_text_chars": MAX_TEXT_CHARS,
        "max_upload_mb": MAX_UPLOAD_MB,
        "prosody": {
            "default": DEFAULT_PROSODY,
            "emotion_default": DEFAULT_EMOTION,
            "expressiveness_default": DEFAULT_EXPRESSIVENESS,
            "emotions": list(prosody.PRESETS),
            "story_presets": prosody.STORY_PRESETS,
            "speed": [0.7, 1.3],
            "expressiveness": [0.0, 1.0],
            "pause_scale": [0.5, 2.0],
            "naturalness": [0.0, 1.0],
            "context_pauses": True,
            "intonation": True,
            "pause_ms": {",": 170, ";": 270, ".": 400, "?": 540, "!": 430,
                         "…": 330, "paragraf": 640, "akhir": 760},
            "engine_limits": "Laras tidak punya SSML/emotion/pitch/rate; "
                             "prosodi diatur di gateway (split kalimat, jeda, "
                             "rubberband pitch+tempo, EQ, gain).",
        },
        "longform": {
            "aktif": True,
            "ambang_kata": 20,
            "jeda_kalimat_ms": 200,
            "jeda_paragraf_ms": 500,
            "catatan": "Engine 0.2.1 salah menyambung teks >20 kata "
                       "(x-duration 61,84 s tetapi berkas 30 s). Gateway "
                       "memecah sendiri <=20 kata lalu menyambung PCM.",
        },
        "audio": {
            "preset_default": os.environ.get("AUDIO_PRESET", audiofx.DEFAULT),
            "presets": {
                k: {"label": v["label"], "desc": v["desc"]}
                for k, v in audiofx.PRESETS.items()
            },
            "output_sr": [24000, 48000],
            "engine_native_sr": 24000,
            "catatan": "Codec Mimi berhenti di ~8 kHz dan punya tonjolan "
                       "6-7 kHz; preset hanya EQ + band-limit + denoise pita "
                       "tinggi. Model dan referensi tidak diubah.",
        },
        "reference": {"path": str(ref), "exists": ref.exists(), **ref_meta},
        "models_dir": str(MODELS_DIR),
        "models_present": (MODELS_DIR / "flow_lm_main_int8.onnx").exists(),
        "cache_dir": str(BASE / "cache"),
        "history_entries": len(_history_entries(MAX_HISTORY_FILES)),
        "dedupe_window_s": DEDUPE_WINDOW,
    }


@app.post("/voice/reference")
async def set_reference(file: UploadFile = File(...)):
    ctype = (file.content_type or "").lower()
    suffix = Path(file.filename or "").suffix.lower()
    allowed = {".mp3", ".wav", ".m4a", ".ogg", ".oga", ".flac", ".aac", ".opus"}
    if suffix not in allowed:
        raise HTTPException(415, f"Format tidak didukung. Pakai: {', '.join(sorted(allowed))}")

    raw = await file.read(MAX_UPLOAD_MB * 1024 * 1024 + 1)
    if not raw:
        raise HTTPException(400, "Berkas kosong")
    if len(raw) > MAX_UPLOAD_MB * 1024 * 1024:
        raise HTTPException(413, f"Berkas melebihi {MAX_UPLOAD_MB} MB")

    tmp = UPLOAD_TMP / f"ref-{uuid.uuid4().hex}{suffix}"
    tmp.write_bytes(raw)
    try:
        meta = _probe(tmp)
        if not _has_audio_stream(meta):
            raise HTTPException(400, "Berkas tidak berisi stream audio")
        dur = _duration(meta)
        if dur < MIN_REF_SECONDS:
            raise HTTPException(400, f"Rekaman terlalu pendek ({dur:.1f} s). Butuh minimal {MIN_REF_SECONDS:.0f} detik, ideal 10-15 detik.")
        if dur > MAX_REF_SECONDS:
            raise HTTPException(400, f"Rekaman terlalu panjang ({dur:.1f} s). Maksimal {MAX_REF_SECONDS:.0f} detik.")

        sha = hashlib.sha256(raw).hexdigest()[:12]
        target_wav = REF_DIR / f"reference-{sha}.wav"
        conv = subprocess.run(
            ["ffmpeg", "-y", "-v", "error", "-i", str(tmp),
             "-vn", "-ac", "1", "-ar", "24000", "-c:a", "pcm_s16le", str(target_wav)],
            capture_output=True, text=True, timeout=180,
        )
        if conv.returncode != 0:
            raise HTTPException(400, f"Konversi audio gagal: {conv.stderr.strip()[:200]}")
    finally:
        tmp.unlink(missing_ok=True)

    _ref_pointer().write_text(str(target_wav))
    # simpan juga sebagai current.wav untuk kompatibilitas alat lain
    try:
        link = REF_DIR / "current.wav"
        if link.exists() or link.is_symlink():
            link.unlink()
        link.symlink_to(target_wav.name)
    except OSError:
        pass

    kept = sorted(REF_DIR.glob("reference-*.wav"), key=lambda p: p.stat().st_mtime, reverse=True)
    for old in kept[5:]:
        try:
            old.unlink()
        except OSError:
            pass

    m = _probe(target_wav)
    return {
        "ok": True,
        "reference": str(target_wav),
        "duration_seconds": round(_duration(m), 2),
        "sample_rate": 24000,
        "channels": 1,
        "source_format": suffix.lstrip("."),
        "message": "Rekaman referensi diganti. Sintesis berikutnya memakai suara ini.",
    }


# ---------------------------------------------------------------- progres job

class JobCancelled(Exception):
    pass

_JOBS: dict[str, dict] = {}
_JOB_TASKS: dict[str, "asyncio.Task"] = {}
_JOBS_LOCK = threading.Lock()

def _job_new() -> str:
    jid = uuid.uuid4().hex[:12]
    now = time.time()
    with _JOBS_LOCK:
        for old_id, job in list(_JOBS.items()):
            if now - job.get("created", now) > 3600:
                _JOBS.pop(old_id, None)
        _JOBS[jid] = {
            "id": jid,
            "state": "queued",
            "percent": 0.0,
            "phase": "menunggu",
            "done": 0,
            "total": 0,
            "elapsed": 0.0,
            "created": now,
            "audio_id": None,
            "duration": None,
            "error": None,
            "cancelled": False,
        }
    return jid

def _job_update(jid: str, **kw) -> None:
    with _JOBS_LOCK:
        job = _JOBS.get(jid)
        if job:
            job.update(kw)

def _job_get(jid: str) -> Optional[dict]:
    with _JOBS_LOCK:
        job = _JOBS.get(jid)
        return dict(job) if job else None

class JobProgress:
    """Pelapor progres sintesis: fase + jumlah potongan selesai."""

    def __init__(self, jid: str) -> None:
        self.jid = jid
        self.started = time.time()

    def phase(self, name: str, percent: float) -> None:
        _job_update(self.jid, phase=name, percent=round(percent, 1),
                    elapsed=round(time.time() - self.started, 1), state="running")

    def units(self, done: int, total: int) -> None:
        total = max(total, 1)
        pct = 5.0 + 90.0 * min(done, total) / total
        _job_update(self.jid, done=done, total=total, percent=round(pct, 1),
                    phase="sintesis", elapsed=round(time.time() - self.started, 1),
                    state="running")

    def check(self) -> None:
        job = _job_get(self.jid)
        if job and job.get("cancelled"):
            raise JobCancelled("Sintesis dibatalkan")

async def _run_tts(
    req: TTSRequest,
    text: str,
    voice: Path,
    takes: int,
    progress: Optional[JobProgress] = None,
) -> tuple[bytes, dict]:
    units = 0
    style = _style(req) if req.prosody else None
    preset = _audio_preset(req)
    key = _request_key(req, text, voice, takes, style)
    if progress:
        progress.phase("menyiapkan teks", 2.0)

    # Permintaan identik yang baru selesai dipakai ulang: tidak menulis berkas
    # baru dan tidak menambah baris riwayat.
    hit = _recent_result(key)
    if hit:
        name = str(hit["id"])
        try:
            audio = (OUT_DIR / name).read_bytes()
        except OSError:
            audio = b""
        if audio:
            if progress:
                progress.phase("memakai hasil sebelumnya", 98.0)
            return audio, _result_headers(
                req, name, hit.get("duration"), hit.get("wer") or "",
                "dedupe", int(hit.get("units") or 1), style, preset)

    if req.prosody:
        plan = _plan(req)
        units = len(plan.units)
        pre = WORK_DIR / f"pre-{uuid.uuid4().hex}.wav"
        post = WORK_DIR / f"post-{uuid.uuid4().hex}.wav"
        try:
            wav = await prosody.render(
                client(), ENGINE_URL, plan, str(voice), takes, WORK_DIR,
                on_unit=progress.units if progress else None,
                should_cancel=progress.check if progress else None,
            )
            if progress:
                progress.phase("normalisasi suara", 92.0)
            pre.write_bytes(wav)
            await asyncio.to_thread(prosody.loudnorm, pre, post)
            audio = post.read_bytes()
        except RuntimeError as e:
            raise HTTPException(502, f"Prosodi gagal: {str(e)[:300]}")
        finally:
            pre.unlink(missing_ok=True)
            post.unlink(missing_ok=True)
        cache, wer = "prosody", ""
    else:
        if req.longform and longform.should_split(text):
            if progress:
                progress.phase("memecah naskah", 4.0)
            try:
                audio, units = await longform.render(
                    client(), ENGINE_URL, text, str(voice), takes,
                    on_unit=progress.units if progress else None,
                    should_cancel=progress.check if progress else None,
                )
            except httpx.ConnectError:
                raise HTTPException(503, "Engine Laras tidak berjalan (cek ./status.sh dan ./logs.sh)")
            except httpx.HTTPError as e:
                raise HTTPException(504, f"Engine timeout/gagal: {e.__class__.__name__}")
            except RuntimeError as e:
                raise HTTPException(502, f"Engine menolak teks: {str(e)[:300]}")
            cache, wer = "longform", ""
        else:
            payload = {"text": text, "voice": str(voice), "takes": takes}
            if progress:
                progress.units(0, 1)
            try:
                r = await client().post(f"{ENGINE_URL}/tts", json=payload)
            except httpx.ConnectError:
                raise HTTPException(503, "Engine Laras tidak berjalan (cek ./status.sh dan ./logs.sh)")
            except httpx.HTTPError as e:
                raise HTTPException(504, f"Engine timeout/gagal: {e.__class__.__name__}")
            if r.status_code != 200:
                raise HTTPException(r.status_code, r.text[:500])
            audio = r.content
            cache, wer = r.headers.get("x-cache", ""), r.headers.get("x-wer", "")
            if progress:
                progress.units(1, 1)

    if progress:
        progress.phase("merapikan audio", 96.0)
    try:
        audio = await asyncio.to_thread(
            audiofx.apply_bytes, audio, preset, req.output_sr)
    except (RuntimeError, ValueError) as e:
        raise HTTPException(502, f"Post-processing audio gagal: {str(e)[:300]}")

    if progress:
        progress.phase("menyimpan", 99.0)
    dur = _wav_duration(audio)
    name = f"{datetime.now().strftime('%Y%m%d-%H%M%S')}-{uuid.uuid4().hex[:6]}.wav"
    (OUT_DIR / name).write_bytes(audio)
    _prune_history()
    _record({
        "id": name,
        "text": text,
        "duration": dur,
        "wer": wer,
        "cache": cache,
        "voice": str(voice),
        "takes": takes,
        "story_preset": req.story_preset or None,
        "emotion": (style or {}).get("emotion", req.emotion),
        "speed": (style or {}).get("speed", req.speed),
        "expressiveness": (style or {}).get("expressiveness", req.expressiveness),
        "pause_scale": (style or {}).get("pause_scale", req.pause_scale),
        "naturalness": (style or {}).get("naturalness", req.naturalness),
        "prosody": req.prosody,
        "context_pauses": req.prosody and req.context_pauses,
        "intonation": req.prosody and req.intonation,
        "audio_preset": preset,
        "output_sr": req.output_sr,
        "units": units,
        "request_key": key,
        "created": datetime.now(timezone.utc).isoformat(),
        "bytes": len(audio),
    })

    return audio, _result_headers(req, name, dur, wer, cache, units, style, preset)

async def _run_job(jid: str, req: TTSRequest, text: str, voice: Path, takes: int) -> None:
    progress = JobProgress(jid)
    try:
        _, headers = await _run_tts(req, text, voice, takes, progress)
        _job_update(
            jid, state="done", percent=100.0, phase="selesai",
            audio_id=headers.get("x-audio-id"),
            duration=headers.get("x-duration"),
            elapsed=round(time.time() - progress.started, 1),
        )
    except JobCancelled:
        _job_update(jid, state="cancelled", phase="dibatalkan",
                    elapsed=round(time.time() - progress.started, 1))
    except HTTPException as e:
        _job_update(jid, state="error", phase="gagal",
                    error=str(e.detail)[:300],
                    elapsed=round(time.time() - progress.started, 1))
    except Exception as e:  # noqa: BLE001 - error apa pun harus terlihat di app
        _job_update(jid, state="error", phase="gagal",
                    error=str(e)[:300],
                    elapsed=round(time.time() - progress.started, 1))

@app.post("/tts/job")
async def tts_job(req: TTSRequest):
    """Mulai sintesis di latar belakang; progres dipantau lewat GET /tts/job/{id}."""
    text = req.text.strip()
    if not text:
        raise HTTPException(422, "Teks kosong")
    if len(text) > MAX_TEXT_CHARS:
        raise HTTPException(413, f"Teks maksimal {MAX_TEXT_CHARS} karakter")
    voice = _voice_path(req)
    takes = req.takes or DEFAULT_TAKES
    jid = _job_new()
    task = asyncio.create_task(_run_job(jid, req, text, voice, takes))
    _JOB_TASKS[jid] = task
    task.add_done_callback(lambda _t: _JOB_TASKS.pop(jid, None))
    return {"ok": True, "job_id": jid, "state": "queued", "percent": 0.0}

@app.get("/tts/job/{jid}")
def tts_job_status(jid: str):
    job = _job_get(jid)
    if not job:
        raise HTTPException(404, "Job tidak ditemukan")
    return job

@app.delete("/tts/job/{jid}")
def tts_job_cancel(jid: str):
    job = _job_get(jid)
    if not job:
        raise HTTPException(404, "Job tidak ditemukan")
    _job_update(jid, cancelled=True, phase="membatalkan")
    return {"ok": True, "job_id": jid}

@app.post("/tts")
async def tts(req: TTSRequest):
    text = req.text.strip()
    if not text:
        raise HTTPException(422, "Teks kosong")
    if len(text) > MAX_TEXT_CHARS:
        raise HTTPException(413, f"Teks maksimal {MAX_TEXT_CHARS} karakter")
    voice = _voice_path(req)
    takes = req.takes or DEFAULT_TAKES
    audio, headers = await _run_tts(req, text, voice, takes)
    return Response(content=audio, media_type="audio/wav", headers=headers)


@app.post("/tts/stream")
async def tts_stream(req: TTSRequest, fmt: str = Query("wav", pattern="^(wav|pcm)$")):
    text = req.text.strip()
    if not text:
        raise HTTPException(422, "Teks kosong")
    if len(text) > MAX_TEXT_CHARS:
        raise HTTPException(413, f"Teks maksimal {MAX_TEXT_CHARS} karakter")

    voice = _voice_path(req)
    takes = req.takes or DEFAULT_TAKES

    if req.prosody:
        plan = _plan(req)
        style = plan.style
        c = client()
        if fmt == "pcm":
            async def pcm_gen():
                async for chunk in prosody.stream_pcm(
                        c, ENGINE_URL, plan, str(voice), takes, WORK_DIR):
                    yield chunk
            return StreamingResponse(
                pcm_gen(),
                media_type="audio/L16;rate=24000;channels=1",
                headers={
                    "x-stream": "1",
                    "x-chunks": str(len(plan.units)),
                    "x-emotion": style["emotion"],
                    "x-story-preset": req.story_preset or "custom",
                    "x-naturalness": str(style["naturalness"]),
                    "x-context-pauses": "1" if req.context_pauses else "0",
                    "x-intonation": "1" if req.intonation else "0",
                    "x-audio-preset": "original",
                    "x-takes": str(takes),
                    "cache-control": "no-store",
                },
            )

        async def wav_gen():
            yield _wav_stream_header()
            async for chunk in prosody.stream_pcm(
                    c, ENGINE_URL, plan, str(voice), takes, WORK_DIR):
                yield chunk

        return StreamingResponse(
            wav_gen(),
            media_type="audio/wav",
            headers={
                "x-stream": "1",
                "x-chunks": str(len(plan.units)),
                "x-emotion": style["emotion"],
                "x-story-preset": req.story_preset or "custom",
                "x-naturalness": str(style["naturalness"]),
                "x-context-pauses": "1" if req.context_pauses else "0",
                "x-intonation": "1" if req.intonation else "0",
                "x-audio-preset": "original",
                "x-takes": str(takes),
                "cache-control": "no-store",
            },
        )

    payload = {"text": text, "voice": str(voice), "takes": takes}

    c = client()
    try:
        upstream = await c.send(
            c.build_request("POST", f"{ENGINE_URL}/tts/stream", json=payload,
                            params={"fmt": fmt}),
            stream=True,
        )
    except httpx.ConnectError:
        raise HTTPException(503, "Engine Laras tidak berjalan (cek ./status.sh dan ./logs.sh)")
    except httpx.HTTPError as e:
        raise HTTPException(504, f"Engine timeout/gagal: {e.__class__.__name__}")

    if upstream.status_code != 200:
        body = await upstream.aread()
        await upstream.aclose()
        raise HTTPException(upstream.status_code, body.decode("utf-8", "replace")[:500])

    media = "audio/L16;rate=24000;channels=1" if fmt == "pcm" else "audio/wav"

    async def relay():
        try:
            async for chunk in upstream.aiter_raw():
                if chunk:
                    yield chunk
        finally:
            await upstream.aclose()

    return StreamingResponse(
        relay(),
        media_type=media,
        headers={
            "x-stream": upstream.headers.get("x-stream", "1"),
            "x-chunks": upstream.headers.get("x-chunks", ""),
            "x-cache": upstream.headers.get("x-cache", ""),
            "x-takes": upstream.headers.get("x-takes", ""),
            "cache-control": "no-store",
        },
    )


@app.get("/history")
def history(limit: int = Query(50, ge=1, le=MAX_HISTORY_FILES)):
    return {"items": _history_entries(limit)}


@app.get("/audio/{nama}")
def audio(nama: str, format: str = Query("wav", pattern="^(wav|mp3)$")):
    if not re.fullmatch(r"[0-9]{8}-[0-9]{6}-[0-9a-f]{6}\.wav", nama):
        raise HTTPException(400, "Nama berkas tidak valid")
    p = OUT_DIR / nama
    if not p.exists():
        raise HTTPException(404, "Audio tidak ditemukan")
    if format == "mp3":
        try:
            mp3 = _ensure_mp3(p)
        except RuntimeError as e:
            raise HTTPException(502, f"Konversi MP3 gagal: {str(e)[:200]}")
        return FileResponse(mp3, media_type="audio/mpeg", filename=mp3.name)
    return FileResponse(p, media_type="audio/wav", filename=nama)

@app.delete("/audio/{nama}")
def delete_audio(nama: str):
    if not re.fullmatch(r"[0-9]{8}-[0-9]{6}-[0-9a-f]{6}\.wav", nama):
        raise HTTPException(400, "Nama berkas tidak valid")
    p = OUT_DIR / nama
    removed = False
    for target in (p, _mp3_of(p)):
        try:
            target.unlink()
            removed = True
        except FileNotFoundError:
            pass
        except OSError as e:
            raise HTTPException(500, f"Gagal menghapus: {e}")
    if not removed:
        raise HTTPException(404, "Audio tidak ditemukan")
    _forget(nama)
    return {"ok": True, "deleted": nama}


@app.exception_handler(HTTPException)
async def http_error(request: Request, exc: HTTPException):
    return JSONResponse(status_code=exc.status_code,
                        content={"ok": False, "error": exc.detail})
