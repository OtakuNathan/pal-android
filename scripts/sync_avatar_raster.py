#!/usr/bin/env python3
"""Pin the runtime-selected layered artwork; desktop is not a build dependency."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--client', type=Path, required=True)
    args = parser.parse_args()
    client = args.client.resolve()
    source = client / 'js/pal-raster-art.js'
    content = source.read_text()
    config = (client / 'js/config.js').read_text()
    assert re.search(r'pal:\s*Object.freeze\(\{\s*skin:\s*"pal",\s*renderer:\s*"raster"', config), 'Runtime default is not the raster rig'
    start = content.index('export const artwork = ') + len('export const artwork = ')
    artwork, _ = json.JSONDecoder().raw_decode(content[start:])
    cola = re.search(r'export const colaHandArtwork = `([\s\S]*?)`;', content).group(1)
    assert '${' not in cola
    artwork = artwork.replace('<use id="rest-hand"', cola + '<use id="rest-hand"')
    root = ET.Element('svg', {'viewBox': '0 0 591.333 887'})
    assets = set()
    for layer in ET.fromstring('<layers>' + artwork + '</layers>'):
        group = ET.SubElement(root, 'g', {'data-layer': layer.attrib['class']})
        for child in layer:
            group.append(child)
    for element in root.iter():
        href = element.attrib.get('href', '')
        if href.startswith('__ASSETS__'):
            name = href.removeprefix('__ASSETS__').split('?', 1)[0]
            assert re.fullmatch(r'[a-z-]+\.png', name)
            assets.add(name)
            element.set('href', name)
    output = Path(__file__).resolve().parents[1] / 'android/app/src/main/assets/avatar'
    output.mkdir(parents=True, exist_ok=True)
    data = ET.tostring(root, encoding='utf-8', xml_declaration=True)
    (output / 'pal.svg').write_bytes(data)
    hashes = {}
    for name in sorted(assets):
        path = client / 'assets/model/pal-raster' / name
        shutil.copyfile(path, output / name)
        hashes[name] = hashlib.sha256(path.read_bytes()).hexdigest()
    manifest = {
        'v': 3, 'format': 'raster-svg', 'view_box': [0, 0, 591.333, 887],
        'sha256': hashlib.sha256(data).hexdigest(), 'textures': hashes,
        'source': 'desktop_avatar/client/js/pal-raster-art.js',
        'source_sha256': hashlib.sha256(source.read_bytes()).hexdigest(),
        'selection_sha256': hashlib.sha256((client / 'js/config.js').read_bytes()).hexdigest(),
        'animation_sha256': hashlib.sha256((client / 'js/pal-raster-animation.js').read_bytes()).hexdigest(),
        'adaptations': ['Merge the three SVG layers without changing geometry',
                        'Resolve texture URLs to pinned local assets',
                        'Render persistent-state face and arm motion with native Canvas'],
    }
    (output / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')


if __name__ == '__main__':
    main()
