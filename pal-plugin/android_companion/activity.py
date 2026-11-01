"""Small display projection of resident observations, without tool arguments."""
from dataclasses import dataclass, field


@dataclass
class ActivityProjection:
    sleeping: bool = False
    failed: bool = False
    turns: set[str] = field(default_factory=set)
    tools: dict[str, tuple[str, str]] = field(default_factory=dict)

    def snapshot(self, value):
        self.sleeping = bool(value.get("sleeping"))
        self.failed = bool(value.get("failures") or value.get("safe_modes"))
        self.turns = {str(turn.get("turn_id")) for turn in value.get("turns", []) if turn.get("turn_id")}
        self.tools = {key: pair for key, pair in self.tools.items() if pair[0] in self.turns}

    def event(self, topic, value):
        turn = str(value.get("turn_id") or "")
        if topic == "turn.start":
            self.turns.add(turn)
        elif topic == "turn.end":
            self.turns.discard(turn)
            self.tools = {key: pair for key, pair in self.tools.items() if pair[0] != turn}
        elif topic == "turn.tool_call_before":
            key = str(value.get("tool_call_id") or value.get("call_id") or turn)
            if len(self.tools) < 64:
                self.tools[key] = (turn, str(value.get("tool_name") or value.get("name") or "工具")[:96])
        elif topic in {"turn.tool_call_after", "turn.tool_call_failed"}:
            key = str(value.get("tool_call_id") or value.get("call_id") or turn)
            self.tools.pop(key, None)

    def frame(self):
        mode = "sleeping" if self.sleeping else "error" if self.failed else "working" if self.tools else "thinking" if self.turns else "standby"
        return {"v": 1, "type": "activity", "mode": mode,
                "tool": next(reversed(self.tools.values()))[1] if self.tools else ""}
