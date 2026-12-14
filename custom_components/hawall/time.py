"""Time entities: start/end of the tablet's night-off window."""

from __future__ import annotations

from datetime import time

from homeassistant.components.time import TimeEntity
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .entity import SettingEntity


def parse_hhmm(v) -> time | None:
    try:
        h, m = str(v).split(":")[:2]
        return time(int(h), int(m))
    except (ValueError, TypeError):
        return None


async def async_setup_entry(hass: HomeAssistant, entry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    async_add_entities([NightTime(entry, "night_start"), NightTime(entry, "night_end")])


class NightTime(SettingEntity, TimeEntity):
    @property
    def native_value(self) -> time | None:
        return parse_hhmm(self.setting)  # empty start = night window off

    async def async_set_value(self, value: time) -> None:
        await self.write(value.strftime("%H:%M"))
