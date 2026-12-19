"""One closed wire vocabulary; conversion is separate from channel execution."""
from __future__ import annotations

import json
from dataclasses import dataclass
from enum import StrEnum
from uuid import UUID

VERSION = 1
MAX_TEXT = 8192


class InputSource(StrEnum):
    TEXT = "text"
    VOICE = "voice"


@dataclass(frozen=True)
class Hello:
    device_id: str
    features: tuple[str, ...] = ()


@dataclass(frozen=True)
class Input:
    input_id: str
    text: str
    source: InputSource


@dataclass(frozen=True)
class Ack:
    delivery_id: str


@dataclass(frozen=True)
class SpeechAck:
    delivery_id: str


@dataclass(frozen=True)
class StopSpeech:
    delivery_id: str


ClientFrame = Hello | Input | Ack | SpeechAck | StopSpeech


def _uuid(value: object) -> str:
    if not isinstance(value, str):
        raise ValueError("identifier must be a UUID string")
    return str(UUID(value))


def decode(raw: str) -> ClientFrame:
    if len(raw) > 65536:
        raise ValueError("frame too large")
    body = json.loads(raw)
    if not isinstance(body, dict) or type(body.get("v")) is not int or body["v"] != VERSION:
        raise ValueError("unsupported protocol version")
    kind = body.get("type")
    match kind:
        case "hello":
            allowed = {"v", "type", "device_id"}
            features = body.get("features", [])
            if not isinstance(features, list) or any(not isinstance(item, str) or item not in {"activity.v1", "commands.v1", "radio.v1"} for item in features) or len(features) != len(set(features)):
                raise ValueError("unsupported channel features")
            if "features" in body:
                allowed.add("features")
            result = Hello(_uuid(body.get("device_id")), tuple(features))
        case "input":
            allowed = {"v", "type", "input_id", "text", "source"}
            text = body.get("text")
            if not isinstance(text, str) or not text.strip() or len(text) > MAX_TEXT:
                raise ValueError("text must contain 1–8192 characters")
            result = Input(_uuid(body.get("input_id")), text, InputSource(body.get("source")))
        case "speech_ack" | "speech_stop":
            allowed = {"v", "type", "delivery_id"}
            result = (SpeechAck if kind == "speech_ack" else StopSpeech)(_uuid(body.get("delivery_id")))
        case "ack":
            allowed = {"v", "type", "delivery_id"}
            result = Ack(_uuid(body.get("delivery_id")))
        case _:
            raise ValueError("unknown client frame")
    if body.keys() != allowed:
        raise ValueError("missing or unknown frame fields")
    return result


def frame(kind: str, **values: object) -> dict:
    return {"v": VERSION, "type": kind, **values}
