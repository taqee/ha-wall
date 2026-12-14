"""Buttons: screen on/off, reload, assist, reboot, update."""

from __future__ import annotations

from homeassistant.components.button import ButtonDeviceClass, ButtonEntity
from homeassistant.const import EntityCategory
from homeassistant.core import Event, HomeAssistant, callback
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback
from homeassistant.helpers.event import async_track_state_change_event

from .const import S_CHANNEL
from .entity import HaWallEntity

BUTTONS = {
    "screen_on": ("command_screen_on", None, None),
    "screen_off": ("command_screen_off", None, None),
    "reload": ("command_reload", None, None),
    "assist": ("command_assist", None, None),
    "reboot": ("command_reboot", ButtonDeviceClass.RESTART, EntityCategory.CONFIG),
    "update_app": ("command_update", ButtonDeviceClass.UPDATE, EntityCategory.CONFIG),
}


async def async_setup_entry(hass: HomeAssistant, entry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    async_add_entities(CommandButton(entry, k) for k in BUTTONS)


class CommandButton(HaWallEntity, ButtonEntity):
    def __init__(self, entry, key: str) -> None:
        super().__init__(entry, key)
        self._command, self._attr_device_class, self._attr_entity_category = BUTTONS[key]

    async def async_added_to_hass(self) -> None:
        if eid := self.tablet.entity_id(S_CHANNEL):
            self.async_on_remove(async_track_state_change_event(self.hass, [eid], self._channel_changed))

    @callback
    def _channel_changed(self, _event: Event) -> None:
        self.async_write_ha_state()

    @property
    def available(self) -> bool:
        # Commands can't be queued (a reboot an hour later would be a surprise), so grey them out.
        return self.tablet.connected

    async def async_press(self) -> None:
        await self.tablet.send(self._command)
