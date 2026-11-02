#!/usr/bin/env python3
"""Vendor the selected desktop SVG artwork; does not depend on desktop at build time."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--source', type=Path, required=True)
    args = parser.parse_args()
    source = args.source.resolve()
    content = source.read_text()
    match = re.search(r'function artwork\(id\)\s*\{\s*return `([\s\S]*?)`;\s*\}', content)
    if not match:
        raise SystemExit('Desktop artwork function was not found')
    svg = match.group(1).replace('${id}', 'pal2d')
    if '${' in svg:
        raise SystemExit('Unexpected dynamic artwork input')
    root = ET.fromstring(svg)
    assert root.attrib['viewBox'] == '0 0 320 500'
    body = next(e for e in root.iter() if e.get('data-part') == 'body')
    # The desktop constructor appends the arms after the torso/head for z-order.
    for name in ('arm-left', 'arm-right'):
        arm = next(e for e in body if e.get('data-part') == name)
        body.remove(arm);body.append(arm)
    ET.register_namespace('', 'http://www.w3.org/2000/svg')
    data = ET.tostring(root, encoding='utf-8', xml_declaration=True) + b'\n'
    output = Path(__file__).resolve().parents[1] / 'app/src/main/assets/avatar'
    output.mkdir(parents=True, exist_ok=True)
    (output / 'pal.svg').write_bytes(data)
    revision = subprocess.check_output(['git', '-C', str(source.parent), 'rev-parse', 'HEAD'], text=True).strip()
    manifest = {'v': 2, 'format': 'svg', 'view_box': [0, 0, 320, 500], 'sha256': hashlib.sha256(data).hexdigest(),
        'source': 'desktop_avatar/client/js/pal-svg-avatar.js', 'source_revision': revision,
        'source_sha256': hashlib.sha256(source.read_bytes()).hexdigest(),
        'adaptations': ['Resolve the artwork id to pal2d', 'Apply desktop constructor arm z-order']}
    (output / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')


if __name__ == '__main__':
    main()
