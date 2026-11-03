#!/usr/bin/env python3
"""Reproducible built-in voice bundle. Personal voiceprints are never copied."""
from __future__ import annotations

import argparse
import hashlib
import json
import tarfile
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def checked(data: bytes, spec: dict) -> bytes:
    if len(data) != spec["size"] or hashlib.sha256(data).hexdigest() != spec["sha256"]:
        raise ValueError("voice model integrity check failed")
    return data


def fetched(path: Path, spec: dict) -> bytes:
    if path.exists():
        try:
            return checked(path.read_bytes(), spec)
        except ValueError:
            path.unlink()
    with urllib.request.urlopen(spec["url"], timeout=120) as response:
        data = checked(response.read(spec["size"] + 1), spec)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)
    return data


def pack(output: Path, *, local_pack: Path | None = None) -> None:
    spec = json.loads((ROOT / "scripts/voice_models.json").read_text())
    output.parent.mkdir(parents=True, exist_ok=True)
    cache = ROOT / ".cache/voice"
    cache.mkdir(parents=True, exist_ok=True)
    manifest = {}
    temporary = output.with_suffix(".incoming")
    local = zipfile.ZipFile(local_pack) if local_pack else None
    try:
        if local is None:
            fetched(cache / "kws.tar.bz2", spec["archive"])
        with zipfile.ZipFile(temporary, "w", compression=zipfile.ZIP_STORED) as archive:
            for name, expected in spec["files"].items():
                if local is not None:
                    data = checked(local.read(name), expected)
                elif "member" in expected:
                    with tarfile.open(cache / "kws.tar.bz2") as source:
                        stream = source.extractfile(expected["member"])
                        if stream is None:
                            raise ValueError("missing keyword model")
                        data = checked(stream.read(expected["size"] + 1), expected)
                else:
                    data = fetched(cache / name, expected)
                archive.writestr(zipfile.ZipInfo(name, (2020, 1, 1, 0, 0, 0)), data)
                manifest[name] = expected["sha256"]
            keywords = (ROOT / "scripts/voice_keywords.txt").read_bytes()
            archive.writestr(zipfile.ZipInfo("keywords.txt", (2020, 1, 1, 0, 0, 0)), keywords)
            manifest["keywords.txt"] = hashlib.sha256(keywords).hexdigest()
            archive.writestr(zipfile.ZipInfo("manifest.json", (2020, 1, 1, 0, 0, 0)), json.dumps(manifest, sort_keys=True))
        temporary.replace(output)
    finally:
        if local is not None:
            local.close()
        temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--local-pack", type=Path)
    parser.add_argument("--output", type=Path, default=ROOT / "android/app/src/main/assets/voice/default.zip")
    args = parser.parse_args()
    pack(args.output, local_pack=args.local_pack)
