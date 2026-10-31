"""Bounded UI/transport journal. Pal's original conversation remains authoritative."""
from __future__ import annotations

import hashlib
import json
import os
from collections import OrderedDict
from pathlib import Path
from uuid import uuid4

from .protocol import Input, frame


def project(value: dict) -> dict:
    """Bound only the phone projection; Pal owns the full conversation."""
    packet = dict(value)
    if isinstance(packet.get("text"), str):
        text = packet["text"]
        packet["text"] = text[:8192]
        packet["truncated"] = bool(packet.get("truncated")) or len(text) > 8192
    return packet


class Journal:
    def __init__(self, path: Path):
        self.path = path
        self.claims: OrderedDict[str, dict] = OrderedDict()
        self.messages: list[dict] = []
        self.pending: OrderedDict[str, dict] = OrderedDict()
        self.path.parent.mkdir(parents=True, exist_ok=True)
        if path.exists():
            text = path.read_text()
            lines = text.splitlines()
            for index, line in enumerate(lines):
                try:
                    self._apply(json.loads(line))
                except (ValueError, KeyError, TypeError):
                    if index != len(lines)-1 or text.endswith("\n"):
                        raise ValueError("companion journal is corrupt") from None
        # Received-before-restart never becomes a fresh input automatically.
        self._compact()

    def _apply(self, record: dict) -> None:
        match record["op"]:
            case "claim":
                self.claims[record["input_id"]] = record
            case "view":
                self.messages.append(record["message"])
                self.messages = self.messages[-100:]
            case "send":
                self.pending[record["frame"]["delivery_id"]] = record["frame"]
            case "ack":
                self.pending.pop(record["delivery_id"], None)
            case _:
                raise ValueError("unknown journal record")

    def append(self, record: dict) -> None:
        with self.path.open("a") as out:
            os.chmod(self.path, 0o600)
            out.write(json.dumps(record, ensure_ascii=False, separators=(",", ":"))+"\n")
            out.flush()
            os.fsync(out.fileno())
        self._apply(record)
        if self.path.stat().st_size > 2*1024*1024:
            self._compact()

    def claim(self, value: Input) -> tuple[str, bool]:
        digest = hashlib.sha256((value.source+"\0"+value.text).encode()).hexdigest()
        old = self.claims.get(value.input_id)
        if old is not None:
            if old["digest"] != digest:
                raise ValueError("input identifier was reused with different content")
            return old["request_id"], False
        request = "android_"+str(uuid4())
        self.append({"op": "claim", "input_id": value.input_id, "digest": digest, "request_id": request})
        self.append({"op": "view", "message": {"id": value.input_id, "role": "user", "text": value.text}})
        return request, True

    def outgoing(self, value: dict) -> dict:
        if len(self.pending) >= 128:
            raise BufferError("companion delivery backlog is full")
        packet = {**project(value), "delivery_id": str(uuid4())}
        self.append({"op": "send", "frame": packet})
        return packet

    def acknowledge(self, delivery: str) -> None:
        if delivery in self.pending:
            self.append({"op": "ack", "delivery_id": delivery})

    def history(self) -> dict:
        completed = {item for message in self.messages for item in message.get("input_ids", [])}
        rows = []
        for message in self.messages:
            row = project(message)
            row["phase"] = "complete" if row["role"] == "assistant" or row["id"] in completed else "unknown"
            rows.append(row)
        packet = frame("history", messages=rows)
        while rows and len(json.dumps(packet, ensure_ascii=False, separators=(",", ":")).encode()) > 60000:
            rows.pop(0)
        return packet

    def _compact(self) -> None:
        # Claims are retained beyond the visual window. Clients never auto-resend input.
        self.claims = OrderedDict(list(self.claims.items())[-1024:])
        records = [*self.claims.values(), *({"op": "view", "message": m} for m in self.messages),
                   *({"op": "send", "frame": f} for f in self.pending.values())]
        temporary = self.path.with_suffix(".new")
        with temporary.open("w") as out:
            os.chmod(temporary, 0o600)
            for record in records:
                out.write(json.dumps(record, ensure_ascii=False, separators=(",", ":"))+"\n")
            out.flush(); os.fsync(out.fileno())
        temporary.replace(self.path)
