"""Switches: boolean app settings, the night-off window, and this integration's features."""

from __future__ import annotations

from typing import Any

from homeassistant.components.switch import SwitchEntity
from homeassistant.const import EntityCategory
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .const import (
    CONF_DOORBELL_SENSOR,
    CONF_RELAY,
    DEFAULTS,
    FEAT_BRIGHTNESS,
    FEAT_CHARGING,
    FEAT_CLOCK_CARDS,
    FEAT_DOORBELL,
    FEAT_OFFLINE,
)
from .entity import HaWallEntity, SettingEntity

SETTING_SWITCHES = {
    "idle_clock": False,
    "clock_snow": False,
    "keep_screen_on": True,
    "full_screen_off": True,
    "wave_wake": True,
    "motion_enabled": True,
    "wake_on_motion": True,
    "wake_word": True,
}


async def async_setup_entry(hass: HomeAssistant, entry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    ents: list[SwitchEntity] = [SettingSwitch(entry, k) for k in SETTING_SWITCHES]
    ents.append(NightOffSwitch(entry))
    feats = [FEAT_BRIGHTNESS, FEAT_CLOCK_CARDS, FEAT_OFFLINE]
    if entry.options.get(CONF_RELAY):
        feats.insert(0, FEAT_CHARGING)
    if entry.options.get(CONF_DOORBELL_SENSOR):
        feats.append(FEAT_DOORBELL)
    ents += [FeatureSwitch(entry, f) for f in feats]
    async_add_entities(ents)


class SettingSwitch(SettingEntity, SwitchEntity):
    def __init__(self, entry, key: str) -> None:
        super().__init__(entry, key)
        if SETTING_SWITCHES[key]:
            self._attr_entity_category = EntityCategory.CONFIG

    @property
    def is_on(self) -> bool | None:
        v = self.setting
        return v if isinstance(v, bool) else None

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self.write(True)

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self.write(False)


class NightOffSwitch(SettingEntity, SwitchEntity):
    """On = screen fully off between night_start and night_end (empty start = disabled)."""

    def __init__(self, entry) -> None:
        super().__init__(entry, "night_start")
        self._attr_translation_key = "night_off"
        self._attr_unique_id = f"{entry.entry_id}_night_off"
        self._last_start = "22:00"

    @property
    def is_on(self) -> bool | None:
        v = self.setting
        if v is None:
            return None
        if v:
            self._last_start = str(v)
        return bool(v)

    async def async_turn_on(self, **kwargs: Any) -> None:
        if not self.tablet.settings.get("night_end"):
            await self.tablet.set_setting("night_end", "07:00")
        await self.write(self._last_start)

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self.write("")


class FeatureSwitch(HaWallEntity, SwitchEntity):
    """Turns one of this integration's background features on/off (stored in options)."""

    _attr_entity_category = EntityCategory.CONFIG

    @property
    def is_on(self) -> bool:
        return bool(self.entry.options.get(self.key, DEFAULTS[self.key]))

    async def _set(self, on: bool) -> None:
        # Updating options reloads the entry, which restarts the logic with the new flag.
        self.hass.config_entries.async_update_entry(self.entry, options={**self.entry.options, self.key: on})

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._set(True)

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._set(False)
