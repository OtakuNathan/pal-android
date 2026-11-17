from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
import json
import subprocess
import asyncio

from pal.core.control_action_registry import ControlActionSpec
from pal.control.runtime_contracts import CORE_CONTROL

from pal.channel.contracts import EndpointConfig
from pal.control import ControlAction, ControlCommandSpec
from pal.channel.plugin import ChannelExtension
from pal.channel.provider_manager import FactoryChannelProvider
from pal.core.module_registry import MODULE_TIER_DETACHABLE, ModuleHandle

from .endpoint import CompanionEndpoint
from .hub import CompanionHub
from .pairing import magicdns_host


@dataclass(frozen=True)
class CompanionFactory:
    hub: CompanionHub
    channel_kind: str = "android_companion"
    reload_modules: tuple[str, ...] = ()

    def create(self, record, *, runtime_root: Path):
        return CompanionEndpoint(
            endpoint=EndpointConfig(record.endpoint_id, record.channel_kind, record.binding_key),
            enabled=bool(record.enabled), attached=record.detached_at is None, paired=True,
            data_root=runtime_root/"data/channel"/record.endpoint_id,
            binding_metadata=dict(record.binding_metadata or {}),
            hub=self.hub,
        )


class CompanionPlugin:
    def start(self, scope):
        manager = scope.context.require_port("channel:provider_manager")
        record = manager.repository.get("android_pal")
        if record is not None and record.channel_kind != "android_companion":
            raise ValueError("android_pal belongs to a different channel kind")
        if record is None:
            manager.repository.upsert(endpoint_id="android_pal", channel_kind="android_companion",
                                      binding_key="phone:pal", enabled=True,
                                      binding_metadata={"bind_host": "0.0.0.0", "bind_port": 8767})
        record = manager.repository.get("android_pal")
        binding = dict(record.binding_metadata or {})
        hub = CompanionHub(Path(manager.runtime_root), manager,
                           bind_host=binding.get("bind_host", "0.0.0.0"), bind_port=int(binding.get("bind_port", 8767)))

        def command(invocation):
            return ControlAction(action_kind="android_pair", target_scope="android_companion", route=invocation.route)

        controls = scope.context.port_registry.observe(CORE_CONTROL)

        def prepare_pairing():
            try:
                result = subprocess.run(["tailscale", "status", "--json"], capture_output=True, timeout=5, check=True)
                status = json.loads(result.stdout)
                hostname = magicdns_host(status)
                code = hub.gate.open()
                return {"message": f"手机设置 → 配对 Pal\n主机：{hostname}:{hub.bind_port}\n配对码：{code}\n5 分钟内有效，仅可使用一次。"}
            except (ValueError, KeyError, OSError, subprocess.SubprocessError):
                return {"message": "请先在 Pal 主机启用 Tailscale 和 MagicDNS，再获取手机配对码。"}

        async def pairing(action):
            result = await asyncio.to_thread(prepare_pairing)
            await controls.current.reply(action, result['message'])

        pairing_command = ControlCommandSpec(name="android_pair", handler=command, description="配对一台新的 Android 手机",
                                             usage="/android_pair", show_in_panel=True, panel_button=True, panel_label="配对手机")
        provider = FactoryChannelProvider(provider_id="android_companion", endpoint_types=("android_companion",), factory=CompanionFactory(hub))
        return ModuleHandle(module_id="android_companion", tier=MODULE_TIER_DETACHABLE, detachable=True,
                            channel_extension=ChannelExtension(provider=provider), control_action_handlers={"android_pair": ControlActionSpec(pairing)},
                            control_commands=(pairing_command,))


def build_plugin(context):
    return CompanionPlugin()
