"""Select entities: clock colour theme, Wi-Fi keep-alive mode."""

from __future__ import annotations

from homeassistant.components.select import SelectEntity
from homeassistant.const import EntityCategory
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .const import CLOCK_LANGUAGES, CLOCK_THEMES, KEEPALIVE_MODES
from .entity import SettingEntity

SELECTS = {"clock_theme": CLOCK_THEMES, "clock_language": CLOCK_LANGUAGES, "keepalive_mode": KEEPALIVE_MODES}


async def async_setup_entry(hass: HomeAssistant, entry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    async_add_entities(SettingSelect(entry, k) for k in SELECTS)


class SettingSelect(SettingEntity, SelectEntity):
    def __init__(self, entry, key: str) -> None:
        super().__init__(entry, key)
        self._attr_options = SELECTS[key]
        if key != "clock_theme":
            self._attr_entity_category = EntityCategory.CONFIG

    @property
    def current_option(self) -> str | None:
        v = self.setting
        return v if v in self._attr_options else None

    async def async_select_option(self, option: str) -> None:
        await self.write(option)
