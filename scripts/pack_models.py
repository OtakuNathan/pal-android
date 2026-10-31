#!/usr/bin/env python3
"""Pack existing local models; no model or voiceprint is checked into git."""
from pathlib import Path
import argparse,hashlib,json,zipfile
p=argparse.ArgumentParser();p.add_argument('directory',type=Path);p.add_argument('output',type=Path);a=p.parse_args()
names=['encoder.onnx','decoder.onnx','joiner.onnx','tokens.txt','keywords.txt','ggml-base.bin','silero.bin']
for name in ['speaker.onnx','voiceprint.json']:
    if (a.directory/name).is_file(): names.append(name)
manifest={name:hashlib.sha256((a.directory/name).read_bytes()).hexdigest() for name in names}
with zipfile.ZipFile(a.output,'w',zipfile.ZIP_STORED) as z:
    for name in names:z.write(a.directory/name,name)
    z.writestr('manifest.json',json.dumps(manifest,indent=2))
