"""The actual attachment pixels and phone taps must share one explicit basis."""
import asyncio
import base64
import hashlib
import io
import json
from types import SimpleNamespace
from uuid import uuid4

import pytest
from PIL import Image

from pal.core.main_context import MainContext
from pal.execution.backend import build_execution_runtime
from pal.artifact import ArtifactManager, ArtifactRepository, ArtifactRecordModel, ArtifactRepresentationModel, ArtifactHotStateModel
from pal.core.runtime import PalCore
from pal.execution import register_with_core
from pal.execution.capability_compiler import compile_provider_subtree
from pal.foundation import PalV2Database
from pal.shared.tool_protocol import new_tool_call

from pal_android_browser.capabilities import AndroidProvider
from pal_android_browser.client import AndroidHostClient


class TurnIO:
    scope = "coordinate-test"

    def artifact_scope_for_turn(self, turn_id):
        return self.scope

    def capture_delivery_binding(self, turn_id):
        return {}

    def llm_capabilities_for_turn(self, turn_id):
        return {"supports_vision": True}

    async def send_attachment_for_turn(self, turn_id, attachment):
        raise AssertionError("no external delivery")


@pytest.fixture
def phone(tmp_path):
    blob = io.BytesIO()
    Image.new("RGB", (1080, 1920), "white").save(blob, format="PNG")
    png = blob.getvalue()
    device, session = str(uuid4()), str(uuid4())
    descriptor = {"v": 1, "id": device, "session": session}
    calls = []
    client = AndroidHostClient(protocol="pal.android.v1")

    def http(path, body):
        calls.append((path, body))
        if path == "/v1/device":
            return dict(descriptor)
        request = json.loads(body)
        if request["operation"]["kind"] == "screenshot":
            value = {"surface": {"epoch": 7, "width": 1080, "height": 1920},
                     "app": {"package": "com.example", "activity": ".Canvas"}, "frame_age_ms": 0,
                     "image": {"mime": "image/png", "width": 1080, "height": 1920,
                               "sha256": hashlib.sha256(png).hexdigest(), "base64": base64.b64encode(png).decode()}}
        else:
            value = {"steps": [{"kind": "applied"} for _ in request["operation"]["actions"]],
                     "observation": {"kind": "unavailable", "fault": {"code": "NO_A11Y", "message": "canvas"}}}
        return {"v": 1, "id": request["id"], "kind": "completed", "value": value}

    client._http = http
    database = PalV2Database(tmp_path / "artifacts.sqlite3")
    database.initialize([ArtifactRecordModel, ArtifactRepresentationModel, ArtifactHotStateModel])
    core = PalCore(context=MainContext(execution_runtime=build_execution_runtime()))
    register_with_core(core.context)
    core.publish_module_capabilities("execution")
    runtime = core.context.execution_runtime
    owner = ArtifactManager(runtime_root=tmp_path, repository=ArtifactRepository())
    runtime.provider_registry["artifact:artifact"] = owner
    turn_io = TurnIO()
    runtime.unregister_provider_ref("core:turn_io", expected=runtime.provider_registry.get("core:turn_io"))
    runtime.register_provider_ref("core:turn_io", turn_io, owner_id="core")
    provider = AndroidProvider(client, runtime_root=tmp_path)
    runtime.mount_subtree(SimpleNamespace(mounted_subtree=compile_provider_subtree(
        provider, module_id="android_browser", lifecycle_scope="runtime", detachable=True)))

    def call(name, args):
        return asyncio.run(runtime.execute_tool_async(new_tool_call(name="call_tool", args={"name": name, "args": args}), turn_id="coordinates"))

    try:
        yield SimpleNamespace(call=call, client=client, descriptor=descriptor, calls=calls,
                              owner=owner, turn_io=turn_io, device=device, provider=provider, runtime=runtime)
    finally:
        runtime.shutdown()
        database.close()


def test_resized_inline_pixels_map_to_phone_and_survive_provider_replacement(phone):
    shot = phone.call("android_screenshot", {})
    assert shot.ok, shot.llm_text
    data = shot.structured
    assert (data["width"], data["height"]) == (882, 1568)
    assert (data["viewport_width"], data["viewport_height"]) == (1080, 1920)
    with Image.open(data["path"]) as image:
        assert image.size == (882, 1568)
    exposure = phone.owner.select_prompt_exposure("coordinate-test", "coordinates", "inspect", {"supports_vision": True})
    pixels = base64.b64decode(exposure.inline_parts[0].source_url.split(",", 1)[1])
    assert hashlib.sha256(pixels).hexdigest() == data["sha256"]
    # No in-memory coordinate cache is needed across plugin reloads.
    phone.provider = AndroidProvider(phone.client)
    from pal.execution.contracts import CapabilityCall
    phone.provider.act(CapabilityCall("android_act", {"steps": [
        {"cmd": "tap", "image": data["artifact_id"], "x": 441, "y": 784}]},
        meta={"execution_runtime": phone.runtime, "turn_id": "coordinates"}))
    packet = json.loads(phone.calls[-1][1])
    assert packet["operation"]["actions"] == [{"kind": "tap", "x": 540, "y": 960}]
    assert packet["session"] == phone.descriptor["session"]


@pytest.mark.parametrize("mode", ["outside", "device", "scope", "missing", "session", "retired"])
def test_invalid_image_basis_rejects_entire_batch_before_phone_effects(phone, mode):
    shot = phone.call("android_screenshot", {}).structured
    image = shot["artifact_id"]
    device, x, y = "_", 441, 784
    if mode == "outside": x = 882
    if mode == "device": device = str(uuid4())
    if mode == "scope": phone.turn_io.scope = "another-conversation"
    if mode == "missing": image = "art_missing"
    if mode == "session":
        phone.descriptor["session"] = str(uuid4())
        phone.client._descriptor = None
    if mode == "retired": phone.owner.repository.delete_hot_states(image)
    phone.calls.clear()
    result = phone.call("android_act", {"device": device, "steps": [
        {"cmd": "home"}, {"cmd": "tap", "image": image, "x": x, "y": y}]})
    assert not result.ok
    assert not any(path == "/v1/control" for path, _ in phone.calls)


def test_native_viewport_taps_keep_existing_coordinates(phone):
    result = phone.call("android_act", {"steps": [{"cmd": "tap", "x": 540, "y": 960}]})
    assert result.ok, result.llm_text
    assert json.loads(phone.calls[-1][1])["operation"]["actions"] == [{"kind": "tap", "x": 540, "y": 960}]


def test_mixed_screenshot_sessions_reject_before_any_action(phone):
    first = phone.call("android_screenshot", {}).structured["artifact_id"]
    phone.descriptor["session"] = str(uuid4())
    phone.client._descriptor = None
    second = phone.call("android_screenshot", {}).structured["artifact_id"]
    phone.calls.clear()
    result = phone.call("android_act", {"steps": [
        {"cmd": "tap", "image": first, "x": 10, "y": 10},
        {"cmd": "tap", "image": second, "x": 10, "y": 10}]})
    assert not result.ok and phone.calls == []


def test_native_client_never_silently_ignores_an_unresolved_image(phone):
    from pal_android_browser.client import AndroidError
    with pytest.raises(AndroidError):
        phone.client.request("batch", {"steps": [{"cmd": "tap", "image": "art_unresolved", "x": 5, "y": 5}]})
    assert all(path != "/v1/control" for path, _ in phone.calls)
