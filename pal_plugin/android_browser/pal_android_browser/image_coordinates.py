"""Resolve scoped screenshot references into the pixels actually sent to vision."""
from __future__ import annotations

import hashlib
from pathlib import Path


def artifact_owner(call):
    runtime = call.meta.get("execution_runtime")
    if runtime is None or runtime.turn_io is None:
        raise ValueError("Screenshot coordinates require the current conversation scope")
    scope = runtime.turn_io.artifact_scope_for_turn(str(call.meta.get("turn_id") or "manual"))
    owner = runtime.provider_registry.get("artifact:artifact")
    if not scope or owner is None:
        raise ValueError("Screenshot coordinates require the conversation artifact owner")
    return owner, str(scope)


def image_file(owner, artifact_id: str, scope: str) -> dict:
    from PIL import Image

    description = owner.describe(artifact_id, scope)
    if description["kind"] != "image":
        raise ValueError("Coordinate reference is not an image")
    files = description["files"]
    processed = [item for item in files["processed"] if item["representation"] == "normalized_image"]
    file = processed[0] if processed else files["original"]
    path = Path(file["file_path"])
    with Image.open(path) as image:
        width, height = image.size
    return {"path": str(path), "width": width, "height": height,
            "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}


def convert_steps(call, steps: list[dict], device: str, images: dict | None = None) -> tuple[list[dict], str, str | None]:
    converted = []
    session = None
    for step in steps:
        step = dict(step)
        reference = step.pop("image", None)
        if reference is not None:
            if images is not None:
                if reference not in images:
                    raise ValueError("Screenshot reference unavailable. Capture the screen again before acting")
                image = images[reference]
                basis = image["basis"]
            else:
                owner, scope = artifact_owner(call)
                record = owner.info(reference, scope)["artifact"]
                basis = record["metadata"].get("android_image", {}) if record["source_channel"] == "android_browser" else {}
            if basis.get("v") != 1:
                raise ValueError("Use an artifact_id returned by android_screenshot after this plugin update")
            if device not in {"_", basis["device"]} or (session is not None and session != basis["session"]):
                raise ValueError("Screenshot references must belong to the selected phone and server session")
            if images is None:
                image = image_file(owner, reference, scope)
            x, y = step["x"], step["y"]
            if not 0 <= x < image["width"] or not 0 <= y < image["height"]:
                raise ValueError("Tap is outside the referenced image")
            step.update(x=x * basis["viewport_width"] // image["width"],
                        y=y * basis["viewport_height"] // image["height"])
            device, session = basis["device"], basis["session"]
        converted.append(step)
    return converted, device, session
