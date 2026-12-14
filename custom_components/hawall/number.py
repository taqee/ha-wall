"""Number entities for the tablet's numeric app settings."""

from __future__ import annotations

from homeassistant.components.number import NumberEntity, NumberMode
from homeassistant.const import EntityCategory, PERCENTAGE, UnitOfTime
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .entity import SettingEntity

# key: (min, max, step, unit, mode, config category?)
NUMBERS = {
    "brightness": (0, 255, 1, None, NumberMode.SLIDER, False),
    "clock_brightness": (0, 255, 1, None, NumberMode.SLIDER, False),
    "screen_off_seconds": (0, 3600, 10, UnitOfTime.SECONDS, NumberMode.BOX, True),
    "zoom": (50, 200, 5, PERCENTAGE, NumberMode.BOX, True),
    "font": (50, 200, 5, PERCENTAGE, NumberMode.BOX, True),
    "motion_sensitivity": (1, 100, 1, None, NumberMode.SLIDER, True),
    "reload_hours": (0, 72, 1, UnitOfTime.HOURS, NumberMode.BOX, True),
    "heartbeat_minutes": (1, 30, 1, UnitOfTime.MINUTES, NumberMode.BOX, True),
}


async def async_setup_entry(hass: HomeAssistant, entry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    async_add_entities(SettingNumber(entry, k) for k in NUMBERS)


class SettingNumber(SettingEntity, NumberEntity):
    def __init__(self, entry, key: str) -> None:
        super().__init__(entry, key)
        lo, hi, step, unit, mode, config = NUMBERS[key]
        self._attr_native_min_value = lo
        self._attr_native_max_value = hi
        self._attr_native_step = step
        self._attr_native_unit_of_measurement = unit
        self._attr_mode = mode
        if config:
            self._attr_entity_category = EntityCategory.CONFIG

    @property
    def native_value(self) -> float | None:
        v = self.setting
        if not isinstance(v, (int, float)) or isinstance(v, bool) or v < 0:
            return None  # brightness -1 = follow the system
        return v

    async def async_set_native_value(self, value: float) -> None:
        await self.write(int(value))
