"""One HA Wall tablet: finds its mobile_app registration and sends commands to it."""

from __future__ import annotations

import logging
from typing import Any

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant, State
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers import device_registry as dr, entity_registry as er
from homeassistant.helpers.device_registry import DeviceInfo

from .const import CONF_DEVICE_ID, CONF_ROOM, MOBILE_APP, S_SETTINGS

_LOGGER = logging.getLogger(__name__)


class Tablet:
    """Wraps the tablet's mobile_app device."""

    def __init__(self, hass: HomeAssistant, entry: ConfigEntry) -> None:
        self.hass = hass
        self.entry = entry
        self.device_id: str = entry.data[CONF_DEVICE_ID]
        self.room: str = entry.data.get(CONF_ROOM) or entry.title

    # ---- registry lookups (done live, so a re-registered app is picked up) ----

    @property
    def device(self) -> dr.DeviceEntry | None:
        return dr.async_get(self.hass).async_get(self.device_id)

    @property
    def device_info(self) -> DeviceInfo:
        """Attach our entities to the tablet's existing mobile_app device."""
        dev = self.device
        ids = set(dev.identifiers) if dev else {(MOBILE_APP, self.device_id)}
        return DeviceInfo(identifiers=ids)

    def _mobile_entry(self) -> ConfigEntry | None:
        dev = self.device
        if dev is None:
            return None
        for entry_id in dev.config_entries:
            e = self.hass.config_entries.async_get_entry(entry_id)
            if e is not None and e.domain == MOBILE_APP:
                return e
        return None

    @property
    def webhook_id(self) -> str | None:
        e = self._mobile_entry()
        return e.data.get("webhook_id") if e else None

    def entity_id(self, key: str) -> str | None:
        """Entity id of one of the app's sensors, e.g. battery_level."""
        wh = self.webhook_id
        if not wh:
            return None
        ent_reg = er.async_get(self.hass)
        for platform in ("sensor", "binary_sensor"):
            if eid := ent_reg.async_get_entity_id(platform, MOBILE_APP, f"{wh}_{key}"):
                return eid
        return None

    def state(self, key: str) -> State | None:
        eid = self.entity_id(key)
        return self.hass.states.get(eid) if eid else None

    @property
    def settings(self) -> dict[str, Any]:
        """Current app settings (attributes of the App Settings sensor)."""
        st = self.state(S_SETTINGS)
        if st is None or st.state in ("unavailable", "unknown"):
            return {}
        return dict(st.attributes)

    # ---- commands ----

    async def send(self, message: str, data: dict[str, Any] | None = None) -> None:
        """Send a command_* message to this tablet only.

        notify.mobile_app_<name> services are keyed by the app's device name, so three
        tablets all called "Wall Tablet" share ONE service. We call mobile_app's notify
        service object directly with this tablet's webhook id as the target instead.
        """
        wh = self.webhook_id
        if not wh:
            raise HomeAssistantError(f"{self.room}: mobile_app registration not found")
        service = self.hass.data.get(MOBILE_APP, {}).get("notify")
        if service is None:
            raise HomeAssistantError("mobile_app notify service is not loaded")
        kwargs: dict[str, Any] = {"target": [wh]}
        if data is not None:
            kwargs["data"] = data
        _LOGGER.debug("%s <- %s %s", self.room, message, data)
        await service.async_send_message(message, **kwargs)

    async def try_send(self, message: str, data: dict[str, Any] | None = None) -> bool:
        """Like send(), but logs instead of raising (for background logic)."""
        try:
            await self.send(message, data)
        except Exception as err:  # noqa: BLE001 - tablet may simply be offline
            _LOGGER.debug("%s: %s not sent: %s", self.room, message, err)
            return False
        return True

    async def set_setting(self, key: str, value: Any) -> None:
        await self.send("command_setting", {key: value})
