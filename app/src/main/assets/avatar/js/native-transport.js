window.PAL_NATIVE_TRANSPORT = (() => {
 let socket;
 return {
  open() {
   socket = {readyState: 1, send(raw) { PalBridge.postMessage(raw); }};
   setTimeout(() => { if(socket.onopen) socket.onopen(); PalBridge.postMessage('{"type":"native_ready"}'); }, 0);
   return socket;
  },
  receive(raw) { if(socket && socket.onmessage) socket.onmessage({data:raw}); }
 };
})();
