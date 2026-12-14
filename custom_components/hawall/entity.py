"""Base entity: lives on the tablet's mobile_app device, reads the App Settings sensor."""

from __future__ import annotations

from typing import Any

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import Event, callback
from homeassistant.helpers.entity import Entity
from homeassistant.helpers.event import async_track_state_change_event

from .const import S_SETTINGS
from .tablet import Tablet

_MISSING = object()


class HaWallEntity(Entity):
    _attr_has_entity_name = True
    _attr_should_poll = False

    def __init__(self, entry: ConfigEntry, key: str) -> None:
        self.entry = entry
        self.tablet: Tablet = entry.runtime_data.tablet
        self.key = key
        self._attr_translation_key = key
        self._attr_unique_id = f"{entry.entry_id}_{key}"
        self._attr_device_info = self.tablet.device_info


class SettingEntity(HaWallEntity):
    """An app setting changed with command_setting; state from App Settings attributes."""

    def __init__(self, entry: ConfigEntry, key: str) -> None:
        super().__init__(entry, key)
        self._optimistic: Any = _MISSING

    async def async_added_to_hass(self) -> None:
        if eid := self.tablet.entity_id(S_SETTINGS):
            self.async_on_remove(async_track_state_change_event(self.hass, [eid], self._settings_changed))

    @callback
    def _settings_changed(self, _event: Event) -> None:
        self._optimistic = _MISSING
        self.async_write_ha_state()

    @property
    def available(self) -> bool:
        return self.key in self.tablet.settings or self._optimistic is not _MISSING

    @property
    def setting(self) -> Any:
        if self._optimistic is not _MISSING:
            return self._optimistic
        return self.tablet.settings.get(self.key)

    async def write(self, value: Any, key: str | None = None) -> None:
        await self.tablet.set_setting(key or self.key, value)
        if key is None or key == self.key:
            self._optimistic = value
        self.async_write_ha_state()
