from __future__ import annotations

import asyncio
import json
from contextvars import ContextVar
from dataclasses import dataclass, replace
from pathlib import Path
from uuid import uuid4

from pal.foundation import ArtifactIngestor
from pal.foundation.diagnostics import exception_reason, diagnostic_reason, public_diagnostics

from pal.execution.contracts import CapabilityCall, CapabilityResult
from pal.execution.tool_facade import EffectReceipt, ToolExecutionError, ToolGuidance
from pal.execution.tool_semantics import INDIRECT_EXTERNAL_READ, INDIRECT_EXTERNAL_WRITE, INDIRECT_UNSAFE_LOCAL_WRITE
from pal.shared import OPERATION_NAMESPACE, RuntimeStatus, capability_action, capability_node
from pal.shared.tool_protocol import EffectOutcome, RetryDirective

from .client import AndroidError, AndroidHostClient
from .devices import AndroidDeviceRouter
from .image_coordinates import artifact_owner, convert_steps, image_file
from .models import (ActInput, ActOutput, DevicesOutput, EmptyInput, ObserveInput,
                     QueryInput, QueryOutput, ScreenOutput, DeviceInput, AppsOutput,
                     ScreenshotInput, ScreenshotOutput, FocusOutput)


# These bindings belong to one SDK invocation, including its worker thread.
image_peer: ContextVar = ContextVar("android_image_peer", default=None)
image_dimensions: ContextVar = ContextVar("android_image_dimensions", default=None)


def compact_node(node):
    """Keep hierarchy and actionable facts; omit empty/default framework fields."""
    if isinstance(node, list):
        return [compact_node(child) for child in node]
    if not isinstance(node, dict):
        return node
    out = {}
    for key in ("text", "id", "desc", "class", "bounds"):
        if node.get(key) not in (None, "", [], {}):
            out[key] = node[key]
    for key in ("clickable", "long_clickable", "checkable", "checked", "focused",
                "selected", "scrollable", "editable", "password"):
        if node.get(key) is True:
            out[key] = True
    for key in ("enabled", "visible"):
        if node.get(key) is False:
            out[key] = False
    if node.get("password"):
        for key in ("text", "desc"):
            if key in out:
                out[key] = "[password]"
    if node.get("children"):
        out["children"] = [compact_node(child) for child in node["children"]]
    return out


def screen(result: dict) -> dict:
    # Missing/malformed state is an observation failure, never an empty success.
    return ScreenOutput.model_validate({
        **{key: result[key] for key in ("package", "activity", "width", "height")},
        "tree": compact_node(result["tree"]),
        **{key: result[key] for key in ("workspace", "generation", "truncated") if key in result},
    }).model_dump()


def guidance(purpose: str, use_when: str, terms: tuple[str, ...]) -> ToolGuidance:
    return ToolGuidance(
        purpose=purpose, use_when=use_when,
        do_not_use_when="PC/browser control, arbitrary shell commands, or autonomous app business workflows.",
        search_domain="android", search_domain_aliases=("phone", "mobile"),
        search_domain_description="Observe and operate Android apps through a paired accessibility host.",
        search_objects=("phone",), search_terms=terms,
        search_intents=("操作安卓手机", "查看手机页面"),
    )


def android_error_reason(exc: AndroidError) -> str:
    reason = exception_reason(exc)
    # Legacy HTTP hosts may put an error object in msg/error. Their original
    # payload is retained in details; do not display Python's dict repr.
    remote = exc.details.get("msg") or exc.details.get("error")
    return diagnostic_reason(remote) if remote else reason


def success(data: dict, *, applied: bool = False, hint: str = "") -> CapabilityResult:
    visible = {**data, **public_diagnostics({
        key: data[key] for key in ("results", "snapshot_error", "registration_error") if key in data})}
    return CapabilityResult(
        status=RuntimeStatus.OK, structured=data,
        llm_text=json.dumps(visible, ensure_ascii=False, separators=(",", ":")),
        effect_receipt=EffectReceipt(outcome=EffectOutcome.APPLIED) if applied else None,
        recovery_hint=hint,
    )


@capability_node(namespace=OPERATION_NAMESPACE, scope="module", kind="module",
                 source="plugin:android_browser", target_kind="module")
@dataclass
class AndroidProvider:
    client: AndroidHostClient | AndroidDeviceRouter
    module_id: str = "android_browser"
    runtime_root: Path | None = None

    def read(self, command: str, args: dict | None = None, *, device: str = "_") -> dict:
        try:
            return self.client.request(command, args, device=device)
        except AndroidError as exc:
            raise ToolExecutionError(android_error_reason(exc), error_code="android_read_failed", details=exc.details,
                                     retry=RetryDirective.SAFE, effect_receipt=EffectReceipt(outcome=EffectOutcome.NONE),
                                     recovery_hint="Check device readiness and pairing before retrying the observation.") from exc

    @capability_action(namespace=OPERATION_NAMESPACE, scope="module", family="android", action_name="devices",
                       guidance=guidance("List paired Android devices and their readiness.", "Choose a connected phone.", ("list", "devices")),
                       InputModel=EmptyInput, OutputModel=DevicesOutput, aliases=("android_devices",),
                       execution=INDIRECT_EXTERNAL_READ(is_parallel_safe=False))
    def devices(self, call: CapabilityCall) -> CapabilityResult:
        EmptyInput.model_validate(call.args)
        result = self.read("devices")
        # Exclude pairing/transport bookkeeping from model context.
        devices = [{k: d[k] for k in ("id", "name", "model", "sdk", "online", "ready", "leased") if k in d}
                   for d in result["value"]]
        return success({"devices": devices})

    @capability_action(namespace=OPERATION_NAMESPACE, scope="module", family="android", action_name="apps",
                       guidance=guidance("List launchable apps and their package names.",
                                         "Find an app package before launching it.", ("apps", "packages")),
                       InputModel=DeviceInput, OutputModel=AppsOutput, aliases=("android_apps",),
                       examples=({},), execution=INDIRECT_EXTERNAL_READ(is_parallel_safe=False))
    def apps(self, call: CapabilityCall) -> CapabilityResult:
        args = DeviceInput.model_validate(call.args)
        return success({"apps": self.read("apps", device=args.device)["value"]})

    @capability_action(namespace=OPERATION_NAMESPACE, scope="module", family="android", action_name="focus",
                       guidance=guidance("Inspect the owned desktop's active editor session without requiring editable accessibility nodes.",
                           "After clicking an input field, obtain a ready editor lease before input(by=focus). Android 13+ native host required. Ready requires exclusive app tasks and a focused owned window. A tap or visible keyboard alone does not prove focus. Unavailable is a refusal, never permission to paste blindly.",
                           ("focus", "editor", "keyboard", "typing")),
                       InputModel=DeviceInput, OutputModel=FocusOutput, aliases=("android_focus",),
                       examples=({},), execution=INDIRECT_EXTERNAL_READ(is_parallel_safe=False))
    def focus(self, call: CapabilityCall) -> CapabilityResult:
        args = DeviceInput.model_validate(call.args)
        return success({"focus": self.read("focus", device=args.device)["focus"]})

    @capability_action(namespace=OPERATION_NAMESPACE, scope="module", family="android", action_name="observe",
                       guidance=guidance("Read a self-contained current app accessibility snapshot.",
                                         "Inspect app, page, text, controls and bounds. Offscreen/recycled content may be absent; scroll then observe.", ("observe", "screen", "tree")),
                       InputModel=ObserveInput, OutputModel=ScreenOutput, aliases=("android_observe",), examples=({},),
                       execution=INDIRECT_EXTERNAL_READ(is_parallel_safe=False))
    def observe(self, call: CapabilityCall) -> CapabilityResult:
        args = ObserveInput.model_validate(call.args)
        return success(screen(self.read("dump", {"all_windows": args.all_windows}, device=args.device)))

    @capability_action(namespace=OPERATION_NAMESPACE, scope="module", family="android", action_name="screenshot",
                       guidance=guidance("Capture the owned Android desktop as a PNG and attach its conversation artifact.",
                           "Inspect pixels when accessibility is incomplete or unavailable. width/height and path describe the final attachment image, including Core resizing. For visual clicks use tap(image=artifact_id,x,y) in android_act: the tool scales image pixels to the native viewport. Without image, tap uses native viewport coordinates. Core delivers pixels only to vision-capable models.",
                           ("screenshot", "image", "vision", "pixels")),
                       InputModel=ScreenshotInput, OutputModel=ScreenshotOutput, aliases=("android_screenshot",),
                       examples=({},), metadata={"async_required": True}, execution=INDIRECT_UNSAFE_LOCAL_WRITE(is_parallel_safe=False))
    async def screenshot(self, call: CapabilityCall) -> CapabilityResult:
        args = ScreenshotInput.model_validate(call.args)
        runtime = call.meta.get("execution_runtime")
        root = getattr(runtime, "runtime_root", None) or self.runtime_root
        if root is None:
            raise ToolExecutionError("Screenshot cache has no runtime root", error_code="android_cache_unavailable")
        result = await asyncio.to_thread(self.read, "screenshot", {"max_edge": args.max_edge}, device=args.device)
        png = result["png"]
        turn_id = str(call.meta.get("turn_id") or "manual")
        stored = ArtifactIngestor(Path(root)).store_bytes(channel_kind="android_browser", bucket_id=turn_id,
            file_name=f"android-{uuid4().hex[:12]}.png", content=png, mime_type="image/png")
        identity = result.get("device_id")
        if identity and result.get("session"):
            stored = replace(stored, metadata={"android_image": {"v": 1, "device": identity,
                "session": result["session"], "viewport_width": result["viewport_width"],
                "viewport_height": result["viewport_height"]}})
        data = {key: value for key, value in result.items() if key not in {"ok", "png", "device_id", "session"}}
        data.update(device=args.device, path=stored.local_cached_path, artifact_id=None, registration="unavailable", registration_error=None)
        owner = getattr(runtime, "provider_registry", {}).get("artifact:artifact")
        messages = ()
        port = image_peer.get()
        if owner is not None or port is not None:
            try:
                if port is not None:
                    imported = await port.import_stored(stored, turn_id, "android_browser")
                else:
                    imported = await owner.import_local_for_turn(stored, runtime=runtime, turn_id=turn_id, source_channel="android_browser")
                if imported.status == RuntimeStatus.OK:
                    data.update(artifact_id=imported.structured["artifact_id"], registration="registered")
                    messages = imported.context_messages
                    if port is None:
                        _, scope = artifact_owner(call)
                        data.update(image_file(owner, data["artifact_id"], scope))
                    else:
                        facts = await port.coordinates(data["artifact_id"])
                        data.update({key: facts[key] for key in ("width", "height", "sha256")})
                    data["device"] = identity or args.device
                else:
                    data.update(registration="failed", registration_error=imported.llm_text)
            except Exception as exc:
                data.update(registration="unknown", registration_error=exception_reason(exc))
        hint = ("Image registered; do not import it again. Core attaches pixels only when the model supports vision."
                if data["registration"] == "registered" else
                "Image saved. Reconcile uncertain registration with search_artifacts; when registration is unavailable, import_artifact with path.")
        return replace(success(data, applied=True, hint=hint), context_messages=messages)

    @capability_action(namespace=OPERATION_NAMESPACE, scope="module", family="android", action_name="query",
                       guidance=guidance("Find all current controls by resource id, text, description or class.",
                                         "Resolve a target or disambiguate duplicates; nth uses this match order. Results are live, not durable element handles.", ("find", "query", "controls")),
                       InputModel=QueryInput, OutputModel=QueryOutput, aliases=("android_query",),
                       examples=({"by": "textContains", "value": "设置"},), execution=INDIRECT_EXTERNAL_READ(is_parallel_safe=False))
    def query(self, call: CapabilityCall) -> CapabilityResult:
        args = QueryInput.model_validate(call.args)
        result = self.read("find_all", {"by": args.by, "value": args.value, "timeout": 0}, device=args.device)
        return success({"matches": [compact_node(n) for n in result["value"]]})

    @capability_action(namespace=OPERATION_NAMESPACE, scope="module", family="android", action_name="act",
                       guidance=guidance("Execute up to eight explicit UI primitives, stop on error, then return a fresh screen.",
                                         "Tap/type/swipe/navigate in an observed Android app. For screenshot-based taps pass image=artifact_id and x/y in the returned image's pixels; the tool handles scaling. Omitted image means native viewport pixels, suitable for accessibility bounds. Capture again after page changes; a screenshot reference does not guarantee the UI is unchanged. Batch only known steps. For node-free typing: click, inspect android_focus, then input(by=focus,package,editor,text). If no editor connection exists, explicit input(by=clipboard,package,text) sends one display-scoped Ctrl+V on an unlocked phone and temporarily replaces the clipboard. Its unverified receipt stops the batch: inspect a screenshot before continuing. No select-all or Enter is sent. Reconcile uncertain input before retrying.", ("tap", "input", "swipe", "launch", "batch")),
                       InputModel=ActInput, OutputModel=ActOutput, aliases=("android_act",),
                       examples=({"steps": [{"cmd": "launch", "package": "com.android.settings"}]},),
                       execution=INDIRECT_EXTERNAL_WRITE(is_parallel_safe=False))
    def act(self, call: CapabilityCall) -> CapabilityResult:
        args = ActInput.model_validate(call.args)
        try:
            steps, device, session = convert_steps(call,
                [step.model_dump(exclude_unset=True) for step in args.steps], args.device, image_dimensions.get())
        except (ValueError, KeyError, TypeError, OSError) as exc:
            raise ToolExecutionError(exception_reason(exc), error_code="android_image_coordinates_invalid",
                                     effect_receipt=EffectReceipt(outcome=EffectOutcome.NOT_APPLIED),
                                     retry=RetryDirective.CORRECT_INPUT) from exc
        try:
            result = self.client.request("batch", {
                "steps": steps, "stop_on_error": True,
                **({"expected_session": session} if session is not None else {}),
            }, device=device)
        except AndroidError as exc:
            # Only this versioned protocol can attest rejection before effects.
            outcome = (EffectOutcome.NOT_APPLIED if exc.details.get("receipt_protocol") == "pal.android.v1"
                       and exc.details.get("effect") == "none" else EffectOutcome.UNKNOWN)
            raise ToolExecutionError(android_error_reason(exc), error_code="android_action_uncertain", details=exc.details,
                                     effect_receipt=EffectReceipt(outcome=outcome),
                                     retry=RetryDirective.RECONCILE_FIRST,
                                     recovery_hint="Observe the current phone state; do not replay the batch blindly.") from exc
        results = result.get("results")
        valid = isinstance(results, list) and len(results) == len(args.steps) and all(
            isinstance(r, dict) and r.get("ok") is True for r in results)
        data = {"results": results if isinstance(results, list) else [], "screen": None, "snapshot_error": None}
        if "screen" in result and "snapshot_error" in result:
            # Pal Android captures the receipt and screen under one phone-side lock.
            try:
                data["screen"] = screen(result["screen"]) if result["screen"] is not None else None
                data["snapshot_error"] = result["snapshot_error"]
                if data["screen"] is None and not data["snapshot_error"]:
                    data["snapshot_error"] = "Host returned no snapshot"
            except (ValueError, KeyError, TypeError) as exc:
                data["snapshot_error"] = exception_reason(exc)
        else:
            try:
                # Best-effort settling is read-only; animations must not hide applied actions.
                try:
                    self.client.request("wait_idle", {"ms": 250, "timeout": 2}, device=device)
                except AndroidError:
                    pass
                data["screen"] = screen(self.client.request("dump", {}, device=device))
            except (AndroidError, ValueError, KeyError) as exc:
                data["snapshot_error"] = exception_reason(exc)
        if not valid:
            outcome = EffectOutcome.UNKNOWN
            if result.get("receipt_protocol") == "pal.android.v1" and isinstance(results, list) and results:
                effects = [step.get("effect") for step in results]
                if all(effect in {"applied", "none"} for effect in effects):
                    outcome = EffectOutcome.APPLIED if "applied" in effects else EffectOutcome.NOT_APPLIED
            receipts = public_diagnostics([
                {key: step[key] for key in ("ok", "effect", "error", "code") if key in step}
                for step in data["results"] if isinstance(step, dict)])
            raise ToolExecutionError("Android batch stopped or returned incomplete results. Step receipts: "
                                     + json.dumps(receipts, ensure_ascii=False, separators=(",", ":")), error_code="android_batch_partial",
                                     details=data, effect_receipt=EffectReceipt(outcome=outcome),
                                     retry=RetryDirective.RECONCILE_FIRST,
                                     recovery_hint="Inspect per-step receipts and current screen before continuing; do not replay completed steps.")
        return success(data, applied=True, hint="Actions completed. Observe again before continuing." if data["snapshot_error"] else "")
