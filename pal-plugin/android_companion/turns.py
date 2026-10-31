"""Order-independent join of stream completion and Core turn completion."""
from dataclasses import dataclass, field
from typing import assert_never


@dataclass(frozen=True)
class TextDelta:
    text: str


@dataclass(frozen=True)
class SegmentEnd:
    reason: str


@dataclass(frozen=True)
class StreamFailure:
    message: str


ReplyUpdate = TextDelta | SegmentEnd | StreamFailure


@dataclass
class ReplyJoin:
    inputs: set[str] = field(default_factory=set)
    turn_id: str = ""
    partial: str = ""
    final: str | None = None
    ended: str | None = None
    emitted: bool = False

    def accept(self, update: ReplyUpdate) -> None:
        match update:
            case TextDelta(text=text):
                self.partial += text
            case SegmentEnd(reason=reason):
                if reason not in {"tool_calls", "compact_required"}:
                    self.final = self.partial
                self.partial = ""
            case StreamFailure(message=message):
                self.final = message
            case _:
                assert_never(update)

    def ready(self) -> bool:
        return not self.emitted and self.ended is not None and (self.ended != "success" or self.final is not None)
