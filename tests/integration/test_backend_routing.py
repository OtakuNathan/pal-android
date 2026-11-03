"""HTTP receipts and the real Pal Android router against two isolated phones."""
from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import socket
import threading
from unittest.mock import patch
from uuid import uuid4

import pytest
from android_companion.pairing import DeviceRegistry, PairRequest, TailnetPeer
from pal_android_browser.devices import AndroidDeviceRouter
from pal_android_browser.client import AndroidError


class Phone:
    def __init__(self, identifier, token):
        self.identifier, self.token, self.session = identifier, token, str(uuid4())
        self.actions = []
        phone = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def response(self, value):
                assert self.headers["Authorization"] == "Bearer " + phone.token
                data = json.dumps(value).encode()
                self.send_response(200);self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)));self.end_headers();self.wfile.write(data)

            def do_GET(self):
                assert self.path == "/v1/device"
                self.response({"v": 1, "id": phone.identifier, "session": phone.session, "name": "fixture",
                    "model": "fixture", "sdk": 36, "ready": {"accessibility": True, "workspace": True, "human_owned": False}})

            def do_POST(self):
                assert self.path == "/v1/control"
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                assert body["session"] == phone.session
                phone.actions.append(body["operation"])
                frame = {"surface": {"width": 640, "height": 960, "epoch": 1},
                         "app": {"package": "fixture.app", "activity": "fixture.Activity"}, "items": [], "truncated": False}
                self.response({"v": 1, "id": body["id"], "kind": "completed", "value": {
                    "steps": [{"kind": "applied"}], "observation": {"kind": "snapshot", "frame": frame}}})

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True);self.thread.start()

    def close(self):
        self.server.shutdown();self.server.server_close();self.thread.join(timeout=3)


def test_explicit_backend_identity_precedes_effects_and_ambiguity_never_falls_back(tmp_path):
    ids = [str(uuid4()), str(uuid4())];hosts = ["one.fixture.ts.net", "two.fixture.ts.net"]
    registry = DeviceRegistry(tmp_path)
    with ExitStack() as cleanup:
        phones = [Phone(ids[i], letter * 64) for i, letter in enumerate(("a", "b"))]
        for phone in phones:
            cleanup.callback(phone.close)
        for i, phone in enumerate(phones):
            registry.save(registry.candidate(PairRequest(ids[i], f"Phone {i}", "12345678", phone.token), TailnetPeer(f"node-{i}", hosts[i])))
        addresses = {host: phone.server.server_address for host, phone in zip(hosts, phones)}
        original = socket.getaddrinfo

        def resolve(host, port, *args, **kwargs):
            # Controlled fixture DNS maps the registered names to real local servers.
            if host in addresses:
                host, port = addresses[host]
            return original(host, port, *args, **kwargs)

        with patch("socket.getaddrinfo", side_effect=resolve):
            router = AndroidDeviceRouter(tmp_path)
            assert {item["id"] for item in router.request("devices")["value"]} == set(ids)
            with pytest.raises(AndroidError) as ambiguous:
                router.request("batch", {"steps": [{"cmd": "home"}]})
            assert ambiguous.value.details["effect"] == "none" and not any(p.actions for p in phones)
            for identifier in ids:
                receipt = router.request("batch", {"steps": [{"cmd": "home"}]}, device=identifier)
                assert receipt["results"] == [{"ok": True, "effect": "applied"}]
            assert [len(p.actions) for p in phones] == [1, 1]
            phones[0].identifier = ids[1]
            with pytest.raises(AndroidError):
                router.request("batch", {"steps": [{"cmd": "home"}]}, device=ids[0])
            assert [len(p.actions) for p in phones] == [1, 1]
