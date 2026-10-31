import json
from uuid import uuid4

import pytest

from android_companion.journal import Journal
from android_companion.protocol import Input, InputSource, decode
from android_companion.turns import ReplyJoin, TextDelta, SegmentEnd


@pytest.mark.parametrize("body", [
    {"v": True, "type": "hello", "device_id": str(uuid4())},
    {"v": 1, "type": "input", "input_id": str(uuid4()), "text": 12, "source": "voice"},
    {"v": 1, "type": "input", "input_id": str(uuid4()), "text": "x", "source": "unknown"},
    {"v": 1, "type": "hello", "device_id": str(uuid4()), "extra": 1},
    {"v": 1, "type": "shell", "command": "id"},
])
def test_rejects_frames_outside_closed_contract(body):
    with pytest.raises((ValueError, TypeError)):
        decode(json.dumps(body))


def test_persistent_admission_identity_does_not_resubmit_after_reopen(tmp_path):
    value = Input(str(uuid4()), "hello", InputSource.VOICE)
    path = tmp_path/"view.jsonl"
    request, fresh = Journal(path).claim(value)
    assert fresh
    assert Journal(path).claim(value) == (request, False)
    with pytest.raises(ValueError):
        Journal(path).claim(Input(value.input_id, "different", InputSource.VOICE))


def test_journal_only_recovers_incomplete_tail(tmp_path):
    path = tmp_path/"view.jsonl"
    journal = Journal(path)
    packet = journal.outgoing({"type": "notice", "text": "known"})
    with path.open("a") as out:
        out.write('{"op":')
    restored = Journal(path)
    assert restored.pending[packet["delivery_id"]]["text"] == "known"
    with path.open("a") as out:
        out.write('invalid\n')
    with pytest.raises(ValueError):
        Journal(path)


@pytest.mark.parametrize("core_first", [False, True])
def test_final_reply_requires_both_authorities_and_ignores_tool_segments(core_first):
    joined = ReplyJoin()
    joined.accept(TextDelta("tool progress"));joined.accept(SegmentEnd("tool_calls"))
    assert not joined.ready()
    if core_first:
        joined.ended = "success"
    joined.accept(TextDelta("actual answer"));joined.accept(SegmentEnd("stop"))
    if not core_first:
        assert not joined.ready()
        joined.ended = "success"
    assert joined.ready()
    assert joined.final == "actual answer"
    joined.emitted = True
    assert not joined.ready()
