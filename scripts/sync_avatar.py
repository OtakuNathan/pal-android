#!/usr/bin/env python3
"""Import the desktop_avatar client as a versioned build input; never edit its vendored files."""
from pathlib import Path
import argparse, json, shutil, subprocess
root=Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser();p.add_argument('checkout',type=Path);args=p.parse_args()
source=args.checkout.resolve();target=root/'app/src/main/assets/avatar'
if target.exists(): shutil.rmtree(target)
shutil.copytree(source/'client',target)
bridge='''window.PAL_NATIVE_TRANSPORT = (() => {
 let socket;
 return {
  open() {
   socket = {readyState: 0, send(raw) { PalBridge.postMessage(raw); }};
   setTimeout(() => { PalBridge.postMessage('{"type":"native_ready"}'); }, 0);
   return socket;
  },
  receive(raw) {
   const frame=JSON.parse(raw);
   if(frame.type === "native_connection") {
    const wasOpen=socket.readyState===1; socket.readyState=frame.connected ? 1 : 0;
    if(frame.connected && !wasOpen && socket.onopen) socket.onopen();
    if(!frame.connected && wasOpen && socket.onclose) socket.onclose();
   } else if(socket && socket.onmessage) socket.onmessage({data:raw});
  }
 };
})();
'''
(target/'js/native-transport.js').write_text(bridge)
index=target/'index.html';s=index.read_text();pos=s.index('<script');s=s[:pos]+'<script src="js/native-transport.js"></script>\n'+s[pos:];index.write_text(s)
(target/'css/android.css').write_text('html,body { height:100%; overscroll-behavior:none; } @media(max-width:700px) { #chat-panel { max-width:100vw; } }\n')
index.write_text(index.read_text().replace('</head>','<link rel="stylesheet" href="css/android.css">\n</head>'))
revision=subprocess.check_output(['git','-C',str(source),'rev-parse','HEAD'],text=True).strip()
patch=subprocess.check_output(['git','-C',str(source),'diff','--','client'],text=True)
import hashlib
(root/'avatar-lock.json').write_text(json.dumps({'commit':revision,'client_patch_sha256':hashlib.sha256(patch.encode()).hexdigest()},indent=2)+'\n')
