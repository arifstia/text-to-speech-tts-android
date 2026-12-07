"""
Penyambung teks panjang untuk jalur non-prosodi.

Kenapa perlu: engine Laras 0.2.1 memecah teks >20 kata sendiri, tetapi
fungsi `gabung_wav` di dalamnya menghasilkan berkas yang lebih pendek dari
durasi yang dilaporkan (header `x-duration` 61,84 s, berkas nyata 30 s pada
narasi 167 kata). Artinya separuh teks hilang tanpa error.

Gateway karena itu memecah teks menjadi potongan <= 20 kata (di bawah ambang
chunk engine) dan menyambung PCM-nya sendiri dengan header WAV yang benar.
Tidak ada perubahan model, suara, atau sample rate.
"""

from __future__ import annotations

import io
import re
import wave

import httpx

SR = 24000
MAX_WORDS = 20
MIN_WORDS = 4
SENTENCE_GAP_MS = 200
PARAGRAPH_GAP_MS = 500

ABBREV = {"rp", "dr", "prof", "sdr", "dsb", "dll", "dst", "no", "hal", "jl", "kec", "kab"}


def words(s: str) -> int:
    return len(s.split())


def should_split(text: str) -> bool:
    return words(text) > 20


def _sentences(par: str) -> list[str]:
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
            last = re.sub(r"[^\w]", "", prev.split()[-1]).lower() if prev.split() else ""
            if prev.endswith(".") and (last in ABBREV or (len(last) == 1 and last.isalpha())):
                out[-1] = prev + " " + p
                continue
        out.append(p)
    return out


def _split_long(s: str) -> list[str]:
    if words(s) <= MAX_WORDS:
        return [s]
    out, buf, n = [], "", 0
    for w in s.split():
        buf = (buf + " " + w).strip()
        n += 1
        if n >= MAX_WORDS or (w.endswith(",") and n >= MIN_WORDS):
            out.append(buf)
            buf, n = "", 0
    if buf.strip():
        out.append(buf)
    return out


def split(text: str) -> list[tuple[str, int]]:
    """Kembalikan [(potongan, jeda_setelah_ms), ...]."""
    # "..." dipecah menjadi tiga titik oleh pemisah kalimat; jadikan satu "…"
    # supaya tidak muncul potongan berisi "." saja.
    text = re.sub(r"\.{2,}", "…", text)
    text = re.sub(r"\s+([,.;:!?…])", r"\1", text)
    hasil: list[list] = []  # [teks, jeda]
    paras = [p.strip() for p in re.split(r"\n\s*\n+", text.strip()) if p.strip()]
    for par in paras:
        kalimat = _sentences(par)
        for ki, kal in enumerate(kalimat):
            for bagian in _split_long(kal):
                if words(bagian) < MIN_WORDS and hasil:
                    hasil[-1][0] += " " + bagian
                else:
                    hasil.append([bagian, SENTENCE_GAP_MS])
            if hasil:
                hasil[-1][1] = PARAGRAPH_GAP_MS if ki == len(kalimat) - 1 else SENTENCE_GAP_MS
    if hasil:
        hasil[-1][1] = 120
    return [(t, g) for t, g in hasil]


def _read(pcm_wav: bytes) -> bytes:
    with wave.open(io.BytesIO(pcm_wav), "rb") as w:
        if w.getsampwidth() != 2 or w.getnchannels() != 1:
            raise RuntimeError("format engine bukan PCM16 mono")
        if w.getframerate() != SR:
            raise RuntimeError(f"sample rate engine {w.getframerate()} bukan {SR}")
        return w.readframes(w.getnframes())


def _wav(pcm: bytes) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm)
    return buf.getvalue()


async def render(
    client: httpx.AsyncClient,
    engine_url: str,
    text: str,
    voice: str,
    takes: int,
    on_unit=None,
    should_cancel=None,
) -> tuple[bytes, int]:
    """Sintesis per potongan lalu sambung. Kembalikan (wav_bytes, jumlah_potongan).

    `on_unit(done, total)` dipanggil setelah tiap potongan selesai, untuk progres.
    `should_cancel()` dipanggil sebelum tiap potongan; lempar exception untuk berhenti.
    """
    potongan = split(text)
    total = len(potongan)
    pcm_all = bytearray()
    for idx, (teks, jeda) in enumerate(potongan, 1):
        if should_cancel is not None:
            should_cancel()
        r = await client.post(f"{engine_url}/tts",
                              json={"text": teks, "voice": voice, "takes": takes})
        if r.status_code != 200:
            raise RuntimeError(f"engine menolak potongan: {r.text[:200]}")
        pcm_all += _read(r.content)
        pcm_all += b"\x00\x00" * int(SR * jeda / 1000)
        if on_unit is not None:
            on_unit(idx, total)
    return _wav(bytes(pcm_all)), total
