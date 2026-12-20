"""Human pairing is an explicit grant to the slash command provider."""
import json
import os
from pathlib import Path

import sys
sys.path.insert(0, str(Path(__file__).resolve().parent))
from browser_port import browser
from pal.channel.sidecar import run
from pal.foundation.sidecar import SidecarEndpoint, SidecarRpcClient


async def open_pairing(peer: str, body: bytes) -> bytes:
    if peer != "android_pairing" or body != b"open":
        raise PermissionError("Pairing belongs to the control surface")
    client = SidecarRpcClient(SidecarEndpoint(Path(os.environ["PAL_PLUGIN_STATE"]), "android_companion"),
                              request_timeout_seconds=8, unix_only=True)
    receipt = await client.request("open_pairing")
    return json.dumps({"message": receipt["message"]}).encode()


if __name__ == "__main__":
    run("android_companion", __file__, services={"android.pairing.v1": open_pairing, "android.browser.v1": browser})
