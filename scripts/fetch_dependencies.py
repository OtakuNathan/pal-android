#!/usr/bin/env python3
"""Fetch the pinned Android inference runtime, verifying GitHub's published digest."""
from pathlib import Path
import hashlib, urllib.request
root=Path(__file__).resolve().parents[1]
name='sherpa-onnx-2.0.1.aar';digest='a8d09d1d32f3eb8520482c6d3d43fae674681c5b050385967c70a3c2c9bf0ee7'
p=root/'app/libs'/name;p.parent.mkdir(parents=True,exist_ok=True)
if not p.exists() or hashlib.sha256(p.read_bytes()).hexdigest()!=digest:
    with urllib.request.urlopen('https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.1/'+name,timeout=120) as r:
        data=r.read()
    if hashlib.sha256(data).hexdigest()!=digest: raise SystemExit('Sherpa archive checksum mismatch')
    p.write_bytes(data)
