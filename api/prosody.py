"""
Mesin prosodi naratif untuk Laras.

BATAS ENGINE (jujur, sudah diperiksa di kode 0.2.1):
Laras hanya menerima {text, voice, takes}. Tidak ada SSML, emotion
conditioning, pitch, rate, atau style. Jadi semua ekspresi di sini dibuat
di gateway, tanpa mengganti model/referensi:

  1. teks dipecah per kalimat/frasa (paragraf dipertahankan),
  2. tiap potongan disintesis terpisah oleh model yang sama,
  3. jeda ditentukan dari konteks (bukan hanya tanda baca),
  4. tempo & pitch per kalimat diatur rubberband (formant dipertahankan),
  5. kalimat tanya diberi ramp pitch di ekor (bukan sekadar dinaikkan),
  6. kalimat yang belum selesai diberi "lift" tipis, bukan jatuh penuh,
  7. gain + EQ tipis per gaya, lalu loudness disamakan.

Yang TIDAK bisa dilakukan: emosi asli dari model, penekanan per suku kata,
atau kontur tanya penuh seperti TTS komersial. Itu batas model, bukan setelan.
"""

from __future__ import annotations

import asyncio
import io
import re
import subprocess
import tempfile
import wave
from dataclasses import dataclass, field
from pathlib import Path
from typing import AsyncIterator, Optional

import httpx

SR = 24000

# ------------------------------------------------------------------ preset
# rate      : faktor tempo dasar
# pitch     : semitone untuk seluruh kalimat
# pause     : pengali jeda
# shelf     : dB @3 kHz (positif = lebih terang)
# gain      : dB
# q_steps   : langkah pitch di ekor kalimat tanya (0,3,6,9 = +3 st/150 ms)
# lift      : langkah pitch untuk kalimat yang belum selesai
PRESETS: dict[str, dict] = {
    "natural": dict(rate=1.00, pitch=0.0, pause=1.00, shelf=0.0, gain=0.0,
                    q_steps=(0, 4, 7, 10), lift=(0, 1, 2), expr_rate=0.03),
    "sad":     dict(rate=0.90, pitch=-0.5, pause=1.35, shelf=-2.5, gain=-0.4,
                    q_steps=(0, 2, 4, 6), lift=(0, 1, 1.5), expr_rate=0.05),
    "happy":   dict(rate=1.05, pitch=0.4, pause=0.85, shelf=1.5, gain=0.3,
                    q_steps=(0, 4, 7, 10), lift=(0, 2, 3), expr_rate=0.04),
    "curious": dict(rate=0.98, pitch=0.15, pause=1.10, shelf=0.5, gain=0.0,
                    q_steps=(0, 4, 8, 12), lift=(0, 2, 3), expr_rate=0.04),
    "serious": dict(rate=0.96, pitch=-0.2, pause=1.05, shelf=-1.0, gain=0.2,
                    q_steps=(0, 2, 5, 7), lift=(0, 1, 2), expr_rate=0.03),
    "dramatic": dict(rate=0.94, pitch=-0.2, pause=1.30, shelf=0.0, gain=0.5,
                     q_steps=(0, 4, 7, 9), lift=(0, 1, 2), expr_rate=0.05),
    "calm":    dict(rate=0.93, pitch=-0.1, pause=1.20, shelf=-1.5, gain=-0.2,
                    q_steps=(0, 2, 4, 6), lift=(0, 1, 1.5), expr_rate=0.03),
}

# Preset narasi tingkat tinggi: gaya + setelan kontrol sekaligus.
STORY_PRESETS: dict[str, dict] = {
    "natural_story": dict(emotion="natural", pause_scale=1.00, speed=1.00,
                          expressiveness=0.65, naturalness=0.85),
    "emotional_story": dict(emotion="sad", pause_scale=1.10, speed=0.98,
                            expressiveness=0.75, naturalness=0.90),
    "dramatic_story": dict(emotion="dramatic", pause_scale=1.10, speed=0.98,
                           expressiveness=0.80, naturalness=0.90),
    "casual_conversation": dict(emotion="happy", pause_scale=0.80, speed=1.04,
                                expressiveness=0.60, naturalness=0.75),
}

# jeda dasar per tanda baca (ms) — sebelum pengali gaya
PAUSE_BASE = {
    ",": 170,
    ";": 270,
    ":": 270,
    ".": 400,
    "?": 540,
    "!": 430,
    "…": 330,
}
PAUSE_PARAGRAPH = 640
PAUSE_FINAL = 760

# kata yang biasanya diberi penekanan (heuristik per kalimat, bukan per suku kata)
EMPHASIS_WORDS = {
    "sangat", "begitu", "paling", "justru", "ternyata", "rahasia", "menarik",
    "penting", "bayangkan", "selamanya", "berharga", "menyadari", "sederhana",
    "aneh", "tiba-tiba", "sama sekali", "satu-satunya", "luar biasa",
}

# pembuka yang menandai belokan cerita → beri napas sebelum kalimatnya
CONTRAST = {
    "tapi", "tetapi", "namun", "padahal", "justru", "mungkin", "lalu",
    "kemudian", "tiba-tiba", "akhirnya", "karena", "sebaliknya", "sayangnya",
    "bahkan", "ketika", "saat", "kalau",
}

# kata sapaan langsung → sedikit lebih dekat ke pendengar
ADDRESS = {"kamu", "kau", "kita", "anda", "saya"}

ABBREV = {"rp", "dr", "prof", "sdr", "dsb", "dll", "dst", "no", "hal", "jl", "kec", "kab"}


@dataclass
class Unit:
    text: str
    end: str = "."
    para: int = 0
    para_end: bool = False
    last: bool = False
    rate: float = 1.0
    pitch: float = 0.0
    shelf: float = 0.0
    gain: float = 0.0
    pause_ms: int = 400
    pre_ms: int = 0
    q_steps: tuple = ()
    lift_steps: tuple = ()
    emphasis: bool = False


@dataclass
class Plan:
    units: list[Unit] = field(default_factory=list)
    preset: str = "natural"
    rate: float = 1.0
    pitch: float = 0.0
    shelf: float = 0.0
    pause_ratio: float = 0.0
    style: dict = field(default_factory=dict)


# ------------------------------------------------------------------ teks
def _split_paragraphs(text: str) -> list[str]:
    parts = re.split(r"\n\s*\n+", text.strip())
    return [p.strip() for p in parts if p.strip()]


def _split_sentences(par: str) -> list[str]:
    par = re.sub(r"[ \t]+", " ", par)
    par = re.sub(r"([.!?…])(?=[^\s])", r"\1 ", par)
    pieces = re.split(r"(?<=[.!?…])\s+", par)
    out: list[str] = []
    for p in pieces:
        p = p.strip()
        if not p:
            continue
        if out:
            prev = out[-1]
            kata = re.sub(r"[^\w]", "", prev.split()[-1]).lower() if prev.split() else ""
            if prev.endswith(".") and (kata in ABBREV or (len(kata) == 1 and kata.isalpha())):
                out[-1] = prev + " " + p
                continue
        out.append(p)
    return out


def _split_long(s: str, maks: int = 22) -> list[str]:
    if len(s.split()) <= maks:
        return [s]
    bagian = [b.strip() for b in re.split(r"(?<=[,;:])\s+", s) if b.strip()]
    hasil: list[str] = []
    buf = ""
    for b in bagian:
        calon = (buf + " " + b).strip()
        if buf and len(calon.split()) > maks:
            hasil.append(buf)
            buf = b
        else:
            buf = calon
    if buf:
        hasil.append(buf)
    # Kalimat tanpa koma bisa tetap >28 kata (batas engine) → potong paksa.
    akhir: list[str] = []
    for h in hasil:
        kata = h.split()
        if len(kata) <= maks:
            akhir.append(h)
            continue
        for i in range(0, len(kata), maks):
            akhir.append(" ".join(kata[i:i + maks]))
    return akhir


def _end_punct(s: str) -> str:
    s = s.rstrip()
    for c in ["?", "!", "…", ";", ":", ",", "."]:
        if s.endswith(c):
            return c
    return "."


def _first_word(s: str) -> str:
    m = re.search(r"[\w]+", s.lower())
    return m.group(0) if m else ""


def _has_emphasis(s: str) -> bool:
    kata = {re.sub(r"[^\w]", "", w).lower() for w in s.split()}
    return bool(kata & EMPHASIS_WORDS)


# ------------------------------------------------------------------ rencana
def analyze(
    text: str,
    emotion: str = "natural",
    speed: float = 1.0,
    expressiveness: float = 0.7,
    pause_scale: float = 1.0,
    naturalness: float = 0.85,
    context_pauses: bool = True,
    intonation: bool = True,
) -> Plan:
    # "..." jangan sampai jadi tiga kalimat berisi satu titik.
    text = re.sub(r"\.{2,}", "…", text)
    text = re.sub(r"\s+([,.;:!?…])", r"\1", text)
    preset = PRESETS.get(emotion, PRESETS["natural"])
    expr = max(0.0, min(1.0, expressiveness))
    nat = max(0.0, min(1.0, naturalness))
    speed = max(0.7, min(1.3, speed))
    pause_scale = max(0.5, min(2.0, pause_scale))
    # naturalness 0 = tanpa distorsi tempo/pitch/jeda gaya (tetap ada jeda dasar)
    expr = expr * (0.25 + 0.75 * nat)

    plan = Plan(preset=emotion)
    plan.rate = 1 + (preset["rate"] - 1) * expr
    plan.pitch = preset["pitch"] * expr
    plan.shelf = preset["shelf"] * expr
    pause_factor = (1 + (preset["pause"] - 1) * expr) * pause_scale

    # --- susun unit dulu supaya bisa melihat konteks sebelum/sesudah
    sementara: list[Unit] = []
    for pi, par in enumerate(_split_paragraphs(text)):
        kalimat = _split_sentences(par)
        for ki, kal in enumerate(kalimat):
            frags = _split_long(kal)
            for fi, frag in enumerate(frags):
                sementara.append(Unit(
                    text=frag,
                    end=_end_punct(frag),
                    para=pi,
                    para_end=(ki == len(kalimat) - 1 and fi == len(frags) - 1),
                ))

    if not sementara:
        return plan

    n = len(sementara)
    for i, u in enumerate(sementara):
        u.last = i == n - 1
        prev = sementara[i - 1] if i else None
        nxt = sementara[i + 1] if i + 1 < n else None
        kata = len(u.text.split())

        # --- dasar
        pause = PAUSE_BASE.get(u.end, 400)
        pre = 0
        emph = _has_emphasis(u.text)

        # --- konteks: kalimat pendek setelah pernyataan = punchline
        if prev and kata <= 5 and u.end in ".?!" and prev.end in ".!?":
            pre += 170
            pause += 80
        if prev and prev.end == "?":
            pause += 90
        # --- konteks: pembuka belokan cerita
        if _first_word(u.text) in CONTRAST:
            pre += 140
        # --- konteks: sapaan langsung
        if {re.sub(r"[^\w]", "", w).lower() for w in u.text.split()} & ADDRESS:
            pre += 60
        # --- konteks: belum selesai (ellipsis atau koma di tengah cerita)
        if u.end == "…":
            if u.para_end and not u.last:
                pause = 620
            elif nxt and _first_word(nxt.text) in CONTRAST:
                pause = 300          # ditahan, bukan berhenti
            else:
                pause = 300
        # --- konteks: akhir paragraf
        if u.para_end:
            pause = PAUSE_PARAGRAPH
        if u.last:
            pause = PAUSE_FINAL
        # --- penekanan: beri napas sebelum & sesudah, tempo sedikit turun
        if emph:
            pre += 90
            pause += 70

        if not context_pauses:
            pause = PAUSE_BASE.get(u.end, 400)
            pre = 0

        pause = int(round(pause * pause_factor))
        pre = int(round(pre * pause_factor))

        # --- tempo/pitch per kalimat (variasi mikro supaya tidak monoton)
        jitter = (0.012, -0.012, 0.006, -0.006)[i % 4] * expr
        rate = plan.rate * speed * (1 + jitter)
        if emph:
            rate *= 1 - preset["expr_rate"] * expr
        pitch = plan.pitch + (0.12 * (1 if i % 2 else -1) * expr)

        # --- ekor kalimat
        q_steps = ()
        lift_steps = ()
        if intonation:
            if u.end == "?":
                q_steps = tuple(preset["q_steps"])
            elif u.end in ",;:" or (u.end == "…" and not u.para_end and not u.last):
                lift_steps = tuple(preset["lift"])
        if not intonation:
            q_steps = ()

        u.end = u.end
        u.rate = round(rate, 4)
        u.pitch = round(pitch, 3)
        u.shelf = round(plan.shelf, 2)
        u.gain = round(preset["gain"] * expr + (0.9 * expr if emph else 0.0), 2)
        u.pause_ms = pause
        u.pre_ms = pre
        u.q_steps = q_steps
        u.lift_steps = lift_steps
        u.emphasis = emph
        plan.units.append(u)

    # --- anggaran jeda: jangan sampai narasi terputus-putus
    total_kata = sum(len(u.text.split()) for u in plan.units)
    estimasi_bicara = total_kata * 0.40          # detik/kata (konservatif)
    total_jeda = sum(u.pause_ms + u.pre_ms for u in plan.units) / 1000.0
    plan.pause_ratio = total_jeda / (estimasi_bicara + total_jeda + 1e-9)
    if plan.pause_ratio > 0.30:
        skala = 0.30 / plan.pause_ratio
        for u in plan.units:
            u.pause_ms = int(u.pause_ms * skala)
            u.pre_ms = int(u.pre_ms * skala)
        plan.pause_ratio = 0.30

    return plan


# ------------------------------------------------------------------ audio
def _wav_bytes(pcm: bytes) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm)
    return buf.getvalue()


def _read_wav_bytes(data: bytes) -> tuple[bytes, int]:
    with wave.open(io.BytesIO(data), "rb") as w:
        if w.getsampwidth() != 2 or w.getnchannels() != 1:
            raise RuntimeError("format engine bukan PCM16 mono")
        return w.readframes(w.getnframes()), w.getframerate()


def _read_wav(path: Path) -> tuple[bytes, int]:
    with wave.open(str(path), "rb") as w:
        if w.getsampwidth() != 2 or w.getnchannels() != 1:
            raise RuntimeError("format engine bukan PCM16 mono")
        return w.readframes(w.getnframes()), w.getframerate()


def _ffmpeg(args: list[str]) -> None:
    r = subprocess.run(["ffmpeg", "-y", "-v", "error", *args],
                       capture_output=True, text=True, timeout=180)
    if r.returncode != 0:
        raise RuntimeError(f"ffmpeg gagal: {r.stderr.strip()[:300]}")


def _ratio(semitone: float) -> float:
    return 2 ** (semitone / 12)


def trim_edges(pcm: bytes, keep_ms: int = 40, floor_db: float = -45.0) -> bytes:
    """Buang senyap di awal/akhir potongan engine, sisakan margin kecil."""
    import numpy as np

    x = np.frombuffer(pcm, dtype=np.int16)
    if x.size == 0:
        return pcm
    win = int(SR * 0.01)
    n = x.size // win
    if n < 3:
        return pcm
    env = np.sqrt((x[: n * win].astype(np.float32).reshape(-1, win) ** 2).mean(axis=1)) / 32768
    db = 20 * np.log10(env + 1e-9)
    aktif = np.where(db > floor_db)[0]
    if aktif.size == 0:
        return pcm
    a = max(0, (aktif[0] * win) - int(SR * keep_ms / 1000))
    b = min(x.size, ((aktif[-1] + 1) * win) + int(SR * keep_ms / 1000))
    return x[a:b].tobytes()


def process_unit(raw: Path, out: Path, rate: float, pitch_st: float, shelf_db: float) -> None:
    filters = [f"rubberband=tempo={rate:.4f}:pitch={_ratio(pitch_st):.5f}"
               f":formant=preserved:pitchq=quality"]
    if abs(shelf_db) >= 0.5:
        filters.append(f"highshelf=f=3000:g={shelf_db:.2f}")
    _ffmpeg(["-i", str(raw), "-af", ",".join(filters),
             "-ar", str(SR), "-ac", "1", "-c:a", "pcm_s16le", str(out)])


def ramp_tail(src: Path, out: Path, steps: tuple, total: Optional[float] = None,
              xfade: float = 0.03) -> None:
    """Bentuk kontur ekor dengan pitch bertahap (untuk tanya / kalimat menggantung)."""
    if not steps or (len(steps) == 1 and steps[0] == 0):
        out.write_bytes(src.read_bytes())
        return
    pcm, sr = _read_wav(src)
    dur = len(pcm) / (2 * sr)
    if total is None:
        total = min(0.60, max(0.28, dur * 0.35))
    total = min(total, max(0.2, dur - 0.15))
    if dur < 0.55 or total <= 0.1:
        out.write_bytes(src.read_bytes())
        return
    n = len(steps)
    step = total / n
    start = dur - total
    parts = []
    for i, st in enumerate(steps):
        a = 0.0 if i == 0 else start + i * step
        b = start + (i + 1) * step
        filt = (f"rubberband=pitch={_ratio(st):.5f}:formant=preserved" if st else "anull")
        parts.append(f"[0:a]atrim={a:.3f}:{b:.3f},asetpts=PTS-STARTPTS,{filt}[s{i}]")
    chain, prev = "", "s0"
    for i in range(1, n):
        lab = f"j{i}" if i < n - 1 else "o"
        chain += f"[{prev}][s{i}]acrossfade=d={xfade}:c1=tri:c2=tri[{lab}];"
        prev = lab
    _ffmpeg(["-i", str(src), "-filter_complex", ";".join(parts) + ";" + chain.rstrip(";"),
             "-map", "[o]", "-ar", str(SR), "-ac", "1", "-c:a", "pcm_s16le", str(out)])


def _apply_gain(pcm: bytes, gain_db: float) -> bytes:
    if abs(gain_db) < 0.05:
        return pcm
    import numpy as np

    x = np.frombuffer(pcm, dtype=np.int16).astype(np.float32)
    x *= 10 ** (gain_db / 20)
    return np.clip(x, -32768, 32767).astype(np.int16).tobytes()


def _silence(ms: int) -> bytes:
    n = int(SR * ms / 1000) * 2
    return b"\x00" * max(0, n)


async def _unit_audio(client, engine_url, voice, takes, unit, tmp, idx):
    r = await client.post(f"{engine_url}/tts",
                          json={"text": unit.text, "voice": voice, "takes": takes})
    if r.status_code != 200:
        raise RuntimeError(f"engine menolak bagian {idx + 1}: {r.text[:200]}")
    raw = tmp / f"u{idx:03d}-raw.wav"
    # Buang senyap bawaan engine SEBELUM ramp ekor; kalau tidak, ramp jatuh di
    # atas senyap dan tidak terdengar.
    pcm0, _ = _read_wav_bytes(r.content)
    raw.write_bytes(_wav_bytes(trim_edges(pcm0)))

    if unit.rate != 1.0 or unit.pitch != 0.0 or unit.shelf != 0.0:
        proc = tmp / f"u{idx:03d}.wav"
        await asyncio.to_thread(process_unit, raw, proc, unit.rate, unit.pitch, unit.shelf)
    else:
        proc = raw
    if unit.q_steps or unit.lift_steps:
        rised = tmp / f"u{idx:03d}-tail.wav"
        await asyncio.to_thread(ramp_tail, proc, rised, unit.q_steps or unit.lift_steps)
        proc = rised
    pcm, _ = _read_wav(proc)
    return _apply_gain(pcm, unit.gain)


async def render(
    client: httpx.AsyncClient,
    engine_url: str,
    plan: Plan,
    voice: str,
    takes: int,
    workdir: Optional[Path] = None,
    on_unit=None,
    should_cancel=None,
) -> bytes:
    tmp = Path(tempfile.mkdtemp(dir=workdir, prefix="prosodi-"))
    total = len(plan.units)
    try:
        pcm_all = bytearray()
        for idx, u in enumerate(plan.units):
            if should_cancel is not None:
                should_cancel()
            pcm_all += _silence(u.pre_ms)
            pcm_all += await _unit_audio(client, engine_url, voice, takes, u, tmp, idx)
            pcm_all += _silence(u.pause_ms)
            if on_unit is not None:
                on_unit(idx + 1, total)
        return _wav_bytes(bytes(pcm_all))
    finally:
        for p in sorted(tmp.glob("*"), reverse=True):
            p.unlink(missing_ok=True)
        tmp.rmdir()


async def stream_pcm(
    client: httpx.AsyncClient,
    engine_url: str,
    plan: Plan,
    voice: str,
    takes: int,
    workdir: Optional[Path] = None,
) -> AsyncIterator[bytes]:
    tmp = Path(tempfile.mkdtemp(dir=workdir, prefix="prosodi-"))
    try:
        for idx, u in enumerate(plan.units):
            if u.pre_ms:
                yield _silence(u.pre_ms)
            yield await _unit_audio(client, engine_url, voice, takes, u, tmp, idx)
            yield _silence(u.pause_ms)
    finally:
        for p in sorted(tmp.glob("*"), reverse=True):
            p.unlink(missing_ok=True)
        tmp.rmdir()


def loudnorm(wav_path: Path, out_path: Path) -> None:
    _ffmpeg(["-i", str(wav_path),
             "-af", "loudnorm=I=-18:TP=-1.5:LRA=11",
             "-ar", str(SR), "-ac", "1", "-c:a", "pcm_s16le", str(out_path)])
