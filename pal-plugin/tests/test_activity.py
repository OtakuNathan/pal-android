from android_companion.activity import ActivityProjection
from android_companion.protocol import Hello, decode
import json
from uuid import uuid4


def test_activity_is_ephemeral_bounded_and_clears_tools_at_turn_end():
    state = ActivityProjection()
    state.snapshot({"turns": [{"turn_id": "t"}]})
    state.event("turn.tool_call_before", {"turn_id": "t", "call_id": "c", "tool_name": "run_shell", "arguments": {"secret": "do-not-display"}})
    assert state.frame()["mode"] == "working"
    assert "do-not-display" not in json.dumps(state.frame())
    state.event("turn.end", {"turn_id": "t"})
    assert state.frame()["mode"] == "standby" and state.frame()["tool"] == ""
    state.snapshot({"sleeping": True, "turns": []})
    assert state.frame()["mode"] == "sleeping"
    state.snapshot({"sleeping": False, "failures": [{}]})
    assert state.frame()["mode"] == "error"


def test_old_clients_do_not_receive_unnegotiated_frames():
    device = str(uuid4())
    assert decode(json.dumps({"v": 1, "type": "hello", "device_id": device})) == Hello(device)
    assert decode(json.dumps({"v": 1, "type": "hello", "device_id": device, "features": ["activity.v1", "commands.v1"]})).features == ("activity.v1", "commands.v1")
