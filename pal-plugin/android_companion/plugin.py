from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

from pal.channel.contracts import EndpointConfig
from pal.channel.plugin import ChannelExtension
from pal.channel.provider_manager import FactoryChannelProvider
from pal.core.module_registry import MODULE_TIER_DETACHABLE, ModuleHandle

from .endpoint import CompanionEndpoint


@dataclass(frozen=True)
class CompanionFactory:
    channel_kind: str = "android_companion"
    reload_modules: tuple[str, ...] = ()

    def create(self, record, *, runtime_root: Path):
        return CompanionEndpoint(
            endpoint=EndpointConfig(record.endpoint_id, record.channel_kind, record.binding_key),
            enabled=bool(record.enabled), attached=record.detached_at is None, paired=True,
            data_root=runtime_root/"data/channel"/record.endpoint_id,
            binding_metadata=dict(record.binding_metadata or {}),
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
        provider = FactoryChannelProvider(provider_id="android_companion", endpoint_types=("android_companion",), factory=CompanionFactory())
        return ModuleHandle(module_id="android_companion", tier=MODULE_TIER_DETACHABLE, detachable=True,
                            channel_extension=ChannelExtension(provider=provider))


def build_plugin(context):
    return CompanionPlugin()
