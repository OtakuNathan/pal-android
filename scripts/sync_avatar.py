#!/usr/bin/env python3
"""Import the desktop_avatar client as a versioned build input; never edit its vendored files."""
from pathlib import Path
import argparse, json, shutil, subprocess
root=Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser();p.add_argument('checkout',type=Path);args=p.parse_args()
source=args.checkout.resolve();target=root/'app/src/main/assets/avatar'
if target.exists(): shutil.rmtree(target)
shutil.copytree(source/'client',target)
shutil.copyfile(root/'webview/native-transport.js',target/'js/native-transport.js')
index=target/'index.html';s=index.read_text();pos=s.index('<script');s=s[:pos]+'<script src="js/native-transport.js"></script>\n'+s[pos:];index.write_text(s)
shutil.copyfile(root/'webview/android.css',target/'css/android.css')
index.write_text(index.read_text().replace('</head>','<link rel="stylesheet" href="css/android.css">\n</head>'))
revision=subprocess.check_output(['git','-C',str(source),'rev-parse','HEAD'],text=True).strip()
patch=subprocess.check_output(['git','-C',str(source),'diff','--','client'],text=True)
import hashlib
(root/'avatar-lock.json').write_text(json.dumps({'commit':revision,'client_patch_sha256':hashlib.sha256(patch.encode()).hexdigest()},indent=2)+'\n')
