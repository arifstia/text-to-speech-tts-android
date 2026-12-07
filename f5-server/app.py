"""Laras F5-TTS Indonesia — server GPU (Hugging Face Space) untuk aplikasi LarasTTS.

Model  : Eempostor/F5-TTS-INDO-FINETUNE-V2 (fine-tune Bahasa Indonesia, CC-BY-NC-4.0)
Suara  : ref12.wav + ref12.txt, tetap di sisi server (tidak diunggah dari HP)

Endpoint Gradio: api_name="tts"  ->  /gradio_api/call/tts
Input : teks (string)
Output: berkas WAV (filepath)
"""

import os
import re
import time

import gradio as gr
import numpy as np
import soundfile as sf
import spaces
import torch
import torchaudio
from huggingface_hub import hf_hub_download

# --------------------------------------------------------------- referensi suara

DI_SINI = os.path.dirname(os.path.abspath(__file__))
REF_WAV = os.path.join(DI_SINI, "ref12.wav")
with open(os.path.join(DI_SINI, "ref12.txt"), encoding="utf-8") as _f:
    REF_TEXT = _f.read().strip()

# ------------------------------------------------------------- muat model (startup)

REPO_MODEL = "Eempostor/F5-TTS-INDO-FINETUNE-V2"
CKPT = hf_hub_download(REPO_MODEL, "f5_tts_indo_v2.pt")
VOCAB = hf_hub_download(REPO_MODEL, "vocab.txt")

# torchaudio.load butuh torchcodec; di ruang ini cukup pakai soundfile.
_asal_load = torchaudio.load


def _load_soundfile(path, frame_offset=0, num_frames=-1, normalize=True, channels_first=True, **kwargs):
    data, sr = sf.read(str(path), dtype="float32", always_2d=True)
    tensor = torch.from_numpy(data).T.contiguous()
    if frame_offset:
        tensor = tensor[..., frame_offset:]
    if num_frames and num_frames > 0:
        tensor = tensor[..., :num_frames]
    if not channels_first:
        tensor = tensor.T
    return tensor, sr


torchaudio.load = _load_soundfile

from f5_tts.api import F5TTS  # noqa: E402

# ZeroGPU: model boleh (dan harus) diletakkan di cuda di level modul;
# di luar @spaces.GPU ada emulasi CUDA sehingga ini aman.
f5 = F5TTS(model="F5TTS_v1_Base", ckpt_file=CKPT, vocab_file=VOCAB, device="cuda")

NFE = int(os.environ.get("NFE", "16"))
CFG = float(os.environ.get("CFG", "2.0"))
JEDA_MS = 120
MAKS_KARAKTER = 1200

# Hasil yang sama tidak perlu memakai kuota GPU dua kali.
_cache: dict[str, str] = {}
_cache_urut: list[str] = []
_MAKS_CACHE = 30


# ---------------------------------------------------------------------- bantuan

def pecah_kalimat(teks: str, maks: int = 220) -> list[str]:
    """Pecah naskah jadi kalimat pendek; F5 paling stabil di teks pendek."""
    t = re.sub(r"([.!?])(?=[^\s])", r"\1 ", teks.strip())
    t = re.sub(r"\s+", " ", t)
    kalimat = [k.strip() for k in re.split(r"(?<=[.!?])\s+", t) if k.strip()]
    hasil: list[str] = []
    for k in kalimat:
        if len(k) <= maks:
            hasil.append(k)
            continue
        buf = ""
        for bagian in re.split(r"(?<=,)\s+", k):
            buf = (buf + " " + bagian).strip()
            if len(buf) >= maks:
                hasil.append(buf)
                buf = ""
        if buf:
            hasil.append(buf)
    return hasil or [t[:maks]]


def gabung(potongan: list[np.ndarray], sr: int) -> np.ndarray:
    if len(potongan) == 1:
        return potongan[0]
    jeda = np.zeros(int(sr * JEDA_MS / 1000), dtype=np.float32)
    bagian: list[np.ndarray] = []
    for i, p in enumerate(potongan):
        bagian.append(np.asarray(p, dtype=np.float32))
        if i < len(potongan) - 1:
            bagian.append(jeda)
    return np.concatenate(bagian)


def simpan_cache(teks: str, path: str) -> None:
    _cache[teks] = path
    _cache_urut.append(teks)
    while len(_cache_urut) > _MAKS_CACHE:
        lama = _cache_urut.pop(0)
        _cache.pop(lama, None)


# ------------------------------------------------------------------------ GPU

@spaces.GPU(duration=180)
def tts(teks: str):
    teks = (teks or "").strip()
    if not teks:
        raise gr.Error("Teks kosong.")
    if len(teks) > MAKS_KARAKTER:
        teks = teks[:MAKS_KARAKTER]

    kunci = f"{NFE}|{teks}"
    if kunci in _cache and os.path.exists(_cache[kunci]):
        return _cache[kunci]

    hasil: list[np.ndarray] = []
    sr = 24000
    for kalimat in pecah_kalimat(teks):
        wav, sr, _ = f5.infer(
            ref_file=REF_WAV,
            ref_text=REF_TEXT,
            gen_text=kalimat,
            nfe_step=NFE,
            cfg_strength=CFG,
            remove_silence=False,
        )
        hasil.append(np.asarray(wav, dtype=np.float32))

    akhir = gabung(hasil, sr)
    os.makedirs("/tmp/laras-out", exist_ok=True)
    path = f"/tmp/laras-out/hasil-{int(time.time() * 1000)}.wav"
    sf.write(path, akhir, sr)
    simpan_cache(kunci, path)
    return path


demo = gr.Interface(
    fn=tts,
    inputs=gr.Textbox(label="Teks", placeholder="Tulis naskah Bahasa Indonesia…", lines=5),
    outputs=gr.Audio(label="Hasil suara", type="filepath"),
    title="Laras F5-TTS Indonesia",
    description="F5-TTS fine-tune Bahasa Indonesia. Suara referensi tetap di sisi server.",
    api_name="tts",
)

if __name__ == "__main__":
    demo.launch()
