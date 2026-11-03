import json
from dataclasses import replace
from uuid import uuid4

import pytest

from android_companion.pairing import DeviceRegistry, PairingGate, PairRequest, TailnetPeer, magicdns_host, peer_from_whois


def request():
    return PairRequest(str(uuid4()), "My phone", "12345678", "a" * 64)


def test_pairing_requires_running_tailscale_and_magicdns():
    status = {"BackendState": "Running", "CurrentTailnet": {"MagicDNSEnabled": True}, "Self": {"DNSName": "pal.tail123.ts.net."}}
    assert magicdns_host(status) == "pal.tail123.ts.net"
    for changes in ({"BackendState": "Stopped"}, {"CurrentTailnet": None}, {"CurrentTailnet": {"MagicDNSEnabled": False}}, {"Self": None}):
        with pytest.raises(ValueError):
            magicdns_host({**status, **changes})


def test_pairing_code_is_bounded_single_use_and_expires():
    clock = [100.0]
    gate = PairingGate(lambda: clock[0])
    code = gate.open()
    gate.consume(code)
    with pytest.raises(ValueError, match="closed"):
        gate.consume(code)
    code = gate.open()
    for _ in range(5):
        with pytest.raises(ValueError, match="incorrect"):
            gate.consume("00000000" if code != "00000000" else "11111111")
    with pytest.raises(ValueError, match="closed"):
        gate.consume(code)
    code = gate.open()
    clock[0] += 301
    with pytest.raises(ValueError, match="closed"):
        gate.consume(code)


def test_closed_pairing_contract_and_authoritative_tailnet_name():
    value = {"v": 1, "type": "pair", **request().__dict__}
    parsed = PairRequest.decode(json.dumps(value))
    assert parsed.name == "My phone"
    for changes in ({"phone_ip": "127.0.0.1"}, {"rpc_token": "bad"}, {"v": True}, {"device_id": "other"}):
        with pytest.raises(ValueError):
            PairRequest.decode(json.dumps({**value, **changes}))
    assert peer_from_whois({"Node": {"StableID": "node-1", "Name": "Phone.tail123.ts.net."}}) == TailnetPeer("node-1", "phone.tail123.ts.net")
    for node in ({}, {"StableID": "node-1", "Name": "127.0.0.1"}, {"StableID": "node-1", "Name": "evil/a.ts.net"}):
        with pytest.raises(ValueError):
            peer_from_whois({"Node": node})


def test_registry_preserves_other_phones_and_pins_node_identity(tmp_path):
    registry = DeviceRegistry(tmp_path)
    first, second = request(), request()
    peer = TailnetPeer("node-1", "phone.tail123.ts.net")
    registry.save(registry.candidate(first, peer))
    registry.save(registry.candidate(second, replace(peer, node_id="node-2")))
    assert registry.path.stat().st_mode & 0o777 == 0o600
    restored = DeviceRegistry(tmp_path)
    assert set(restored.all()) == {first.device_id, second.device_id}
    with pytest.raises(ValueError, match="another Tailscale"):
        restored.candidate(first, replace(peer, node_id="node-3"))
    # A legitimate DNS rename changes location, never the device/backend id.
    updated = restored.candidate(first, replace(peer, dns_name="renamed.tail123.ts.net"))
    restored.save(updated)
    assert restored.all()[first.device_id].endpoint_id == updated.endpoint_id
    assert restored.all()[second.device_id].rpc_token == second.rpc_token
