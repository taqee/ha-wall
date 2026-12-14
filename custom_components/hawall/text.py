"""Text entity: open a page (path like /lovelace/cameras or full URL) on the tablet."""

from __future__ import annotations

from homeassistant.components.text import TextEntity
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback
from homeassistant.helpers.restore_state import RestoreEntity

from .entity import HaWallEntity


async def async_setup_entry(hass: HomeAssistant, entry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    async_add_entities([OpenPage(entry)])


class OpenPage(HaWallEntity, TextEntity, RestoreEntity):
    _attr_native_max = 255

    def __init__(self, entry) -> None:
        super().__init__(entry, "open_page")
        self._attr_native_value = ""

    async def async_added_to_hass(self) -> None:
        if (last := await self.async_get_last_state()) and last.state not in ("unknown", "unavailable"):
            self._attr_native_value = last.state

    async def async_set_value(self, value: str) -> None:
        value = value.strip()
        if value:
            await self.tablet.send("command_url", {"url": value})
        self._attr_native_value = value
        self.async_write_ha_state()
