"""
Perbaikan kejernihan audio keluaran Laras (post-processing, bukan model).

Temuan dari pengukuran (bukan tebakan):

* Mimi decoder Laras berhenti tajam di ~8 kHz (pita 8-9 kHz turun 24 dB
  dibanding 7-8 kHz), jadi tidak ada udara di atas 8 kHz.
* Ada tonjolan +2..3 dB di 6-7 kHz dibanding rekaman referensi pengguna
  (referensi: 6-7 kHz -13,0 dB relatif 1-2 kHz; hasil engine: -10,7 dB).
  Inilah yang terdengar "berdesis / berbutir".
* Pita 3-4 kHz justru 5,5 dB lebih lemah daripada referensi
  (referensi -10,9 dB; engine -16,4 dB) sehingga konsonan terasa kurang jelas.

Karena itu preset di sini hanya melakukan tiga hal yang terukur:
menaikkan sedikit 3,2 kHz (kejelasan konsonan), menurunkan 6,6 kHz
(desis/tekstur berbutir), dan memotong pita di atas 7,2-7,8 kHz
(sisa fizz di tepi pita codec). Preset `clear`/`soft` menambah
spectral denoise terbatas hanya di atas 4,5 kHz supaya vokal bawah
tidak ikut dikorbankan.

Model, referensi suara, dan sample rate engine tidak diubah.
"""

from __future__ import annotations

import subprocess
import tempfile
from pathlib import Path

NATIVE_SR = 24000

# Denoise hanya pita tinggi: 4,5 kHz ke atas. Bagian bawah dibiarkan utuh
# supaya karakter vokal tidak berubah. Crossover memakai biquad orde-2
# (highpass/lowpass ffmpeg) yang fasenya cocok pada titik potong.
_BAND_DN = (
    "asplit=2[lo_src][hi_src];"
    "[hi_src]highpass=f=4500,afftdn=nr=9:nf=-50[hi_dn];"
    "[lo_src]lowpass=f=4500[lo];"
    "[lo][hi_dn]amix=inputs=2:normalize=0"
)

PRESETS: dict[str, dict] = {
    "original": {
        "label": "Original",
        "desc": "Keluaran engine apa adanya (dasar pembanding).",
        "chain": None,
    },
    "natural": {
        "label": "Natural Voice",
        "desc": "Perbaikan paling ringan: presence +1 dB, desis -2 dB, "
                "batas pita 7,8 kHz. Paling dekat dengan karakter asli.",
        "chain": [
            "equalizer=f=3200:t=q:w=1.0:g=+1",
            "equalizer=f=6600:t=q:w=1.1:g=-2",
            "lowpass=f=7800:poles=2",
        ],
    },
    "clear": {
        "label": "Clear Voice",
        "desc": "Konsonan lebih tegas: presence +2 dB, desis -3 dB, "
                "batas pita 7,6 kHz + denoise terbatas di atas 4,5 kHz.",
        "chain": [
            "equalizer=f=3200:t=q:w=1.0:g=+2",
            "equalizer=f=6600:t=q:w=1.1:g=-3",
            "lowpass=f=7600:poles=2",
            _BAND_DN,
        ],
    },
    "soft": {
        "label": "Soft Voice",
        "desc": "Paling halus: high shelf -1,5 dB di 6,5 kHz, batas pita 7,2 kHz, "
                "denoise pita tinggi. Paling tidak 'tajam', tapi detail atas berkurang.",
        "chain": [
            "equalizer=f=3200:t=q:w=1.0:g=+1.5",
            "equalizer=f=6600:t=q:w=1.1:g=-2.5",
            "highshelf=f=6500:g=-1.5",
            "lowpass=f=7200:poles=2",
            _BAND_DN,
        ],
    },
}

DEFAULT = "natural"


def _ffmpeg(args: list[str], timeout: int = 120) -> None:
    r = subprocess.run(["ffmpeg", "-y", "-v", "error", *args],
                       capture_output=True, text=True, timeout=timeout)
    if r.returncode != 0:
        raise RuntimeError(f"ffmpeg gagal: {r.stderr.strip()[:300]}")


def apply(src: Path, dst: Path, preset: str, out_sr: int = NATIVE_SR) -> None:
    """Terapkan preset ke berkas WAV. `original` + 24 kHz = salinan bit-identik."""
    if preset not in PRESETS:
        raise ValueError(
            f"audio_preset tidak dikenal. Pilihan: {', '.join(PRESETS)}")
    chain = PRESETS[preset]["chain"]

    if chain is None and out_sr == NATIVE_SR:
        dst.write_bytes(src.read_bytes())
        return

    filters = list(chain or [])
    if out_sr != NATIVE_SR:
        filters.append(
            f"aresample={out_sr}:resampler=soxr:precision=28")
    if filters:
        # Limiter hanya bekerja kalau ada puncak yang melewati -1 dBFS;
        # level=false supaya tidak menaikkan gain secara otomatis.
        filters.append("alimiter=limit=0.891:attack=5:release=50:level=false")
    _ffmpeg(["-i", str(src), "-af", ",".join(filters),
             "-ar", str(out_sr), "-ac", "1", "-c:a", "pcm_s16le", str(dst)])


def apply_bytes(data: bytes, preset: str, out_sr: int = NATIVE_SR) -> bytes:
    with tempfile.TemporaryDirectory(prefix="fx-") as d:
        src = Path(d) / "in.wav"
        dst = Path(d) / "out.wav"
        src.write_bytes(data)
        apply(src, dst, preset, out_sr)
        return dst.read_bytes()
