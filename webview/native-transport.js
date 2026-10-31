window.PAL_NATIVE_TRANSPORT = (() => {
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

document.addEventListener("DOMContentLoaded", () => { document.getElementById("chat-panel")?.classList.remove("hidden"); });
