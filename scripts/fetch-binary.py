#!/usr/bin/env python3
"""Ambil binary Laras arm64 resmi dari GHCR tanpa Docker.

Docker tidak tersedia di proot, tapi registry bisa diakses lewat HTTPS biasa.
Kita tarik manifest arm64, unduh layer, lalu ekstrak hanya /usr/local/bin/laras.
"""
import io
import json
import os
import sys
import tarfile
import urllib.request

REPO = "urdemonlord/laras-tts"
TAG = os.environ.get("LARAS_TAG", "0.2.1")
TUJUAN = os.environ.get("LARAS_BIN", os.path.join(os.path.dirname(__file__), "..", "bin", "laras"))


def ambil(url, token=None, accept=None):
    r = urllib.request.Request(url)
    if token:
        r.add_header("Authorization", "Bearer " + token)
    if accept:
        r.add_header("Accept", accept)
    return urllib.request.urlopen(r, timeout=180)


def main():
    token = json.load(ambil(f"https://ghcr.io/token?scope=repository:{REPO}:pull"))["token"]
    idx = json.load(ambil(
        f"https://ghcr.io/v2/{REPO}/manifests/{TAG}", token,
        "application/vnd.oci.image.index.v1+json,application/vnd.docker.distribution.manifest.list.v2+json"))
    arm = [m for m in idx["manifests"] if m["platform"]["architecture"] == "arm64"]
    if not arm:
        sys.exit("tidak ada varian arm64 di image ini")
    man = json.load(ambil(
        f"https://ghcr.io/v2/{REPO}/manifests/{arm[0]['digest']}", token,
        "application/vnd.oci.image.manifest.v1+json"))

    for layer in man["layers"]:
        with ambil(f"https://ghcr.io/v2/{REPO}/blobs/{layer['digest']}", token) as r:
            data = r.read()
        try:
            tf = tarfile.open(fileobj=io.BytesIO(data), mode="r:*")
        except tarfile.TarError:
            continue
        for m in tf.getmembers():
            if m.name in ("usr/local/bin/laras", "./usr/local/bin/laras"):
                os.makedirs(os.path.dirname(TUJUAN), exist_ok=True)
                with open(TUJUAN, "wb") as f:
                    f.write(tf.extractfile(m).read())
                os.chmod(TUJUAN, 0o755)
                print(f"binary disimpan: {os.path.abspath(TUJUAN)}")
                return
    sys.exit("binary laras tidak ditemukan di layer image")


if __name__ == "__main__":
    main()
