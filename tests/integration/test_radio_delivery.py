"""Run with the editable Pal checkout installed; no live runtime is contacted."""
import asyncio
from uuid import uuid4

from pal.channel.contracts import EndpointConfig
from android_companion.endpoint import CompanionEndpoint
from android_companion.journal import Journal
from android_companion.turns import ReplyJoin


def test_copy_uses_real_turn_start_and_never_the_durable_journal(tmp_path):
    endpoint = CompanionEndpoint(endpoint=EndpointConfig("phone", "android_companion", "phone:test"))
    endpoint._journal = Journal(tmp_path / "view.jsonl")
    endpoint._outgoing = asyncio.Queue()
    endpoint._features = ("radio.v1",)
    request, input_id = str(uuid4()), str(uuid4())
    endpoint._requests[request] = input_id
    endpoint._joins[request] = ReplyJoin(inputs={input_id})
    endpoint._core("turn.input_admitted", {"endpoint_id": "phone", "request_id": request,
                   "reply_endpoint_id": "phone", "reply_request_id": request, "turn_id": "t"})
    assert endpoint._outgoing.get_nowait()["type"] == "admitted"
    assert endpoint._outgoing.empty()
    endpoint._core("turn.start", {"endpoint_id": "phone", "reply_target": {"request_id": request}, "turn_id": "t"})
    cue = endpoint._outgoing.get_nowait()
    assert cue == {"v": 1, "type": "turn_started", "request_id": request, "input_ids": [input_id]}
    assert endpoint._outgoing.get_nowait()["type"] == "admitted"
    assert all(value["type"] != "turn_started" for value in endpoint._journal.pending.values())
    assert "turn_started" not in endpoint._journal.path.read_text()
    endpoint._features = ()
    endpoint._core("turn.start", {"endpoint_id": "phone", "reply_target": {"request_id": request}, "turn_id": "t"})
    assert endpoint._outgoing.get_nowait()["type"] == "admitted"
    assert endpoint._outgoing.empty()
