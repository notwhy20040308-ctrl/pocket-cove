"""Backward-compatible shim delegating directed handoff delivery to RuntimeBusClient."""

from .executors.runtime_bus_client import RETRY_WINDOW, RuntimeBusClient


def update(item, settings, *, allow_send):
    client = RuntimeBusClient.from_config_file(
        settings["config"],
        transport_label="-".join(("agent", "pocket")),
    )
    return client.reconcile_stage_delivery(item, dispatch_key="pocket_dispatch", allow_send=allow_send)


__all__ = ["RETRY_WINDOW", "RuntimeBusClient", "update"]
