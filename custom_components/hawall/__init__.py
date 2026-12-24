"""HA Wall: control the HA Wall kiosk tablets and run their background logic."""

from __future__ import annotations

from dataclasses import dataclass

import voluptuous as vol
from homeassistant.config_entries import ConfigEntry
from homeassistant.const import Platform
from homeassistant.core import HomeAssistant, ServiceCall
from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers import config_validation as cv
from homeassistant.helpers.typing import ConfigType

from .const import CONF_DEVICE_ID, DOMAIN, SERVICE_COMMAND
from .logic import TabletLogic
from .tablet import Tablet

PLATFORMS = [
    Platform.BUTTON,
    Platform.NUMBER,
    Platform.SELECT,
    Platform.SWITCH,
    Platform.TEXT,
    Platform.TIME,
    Platform.UPDATE,
]

CONFIG_SCHEMA = cv.config_entry_only_config_schema(DOMAIN)


@dataclass
class HaWallData:
    tablet: Tablet
    logic: TabletLogic


type HaWallConfigEntry = ConfigEntry[HaWallData]


async def async_setup(hass: HomeAssistant, config: ConfigType) -> bool:
    """Register hawall.command: send any command_* to one or more tablets."""

    async def handle_command(call: ServiceCall) -> None:
        devices = call.data[CONF_DEVICE_ID]
        devices = [devices] if isinstance(devices, str) else devices
        sent = 0
        for entry in hass.config_entries.async_loaded_entries(DOMAIN):
            if entry.data[CONF_DEVICE_ID] in devices:
                await entry.runtime_data.tablet.send(call.data["command"], call.data.get("data"))
                sent += 1
        if not sent:
            raise ServiceValidationError("None of the chosen devices is an HA Wall tablet")

    hass.services.async_register(
        DOMAIN,
        SERVICE_COMMAND,
        handle_command,
        schema=vol.Schema(
            {
                vol.Required(CONF_DEVICE_ID): vol.Any(cv.string, [cv.string]),
                vol.Required("command"): cv.string,
                vol.Optional("data"): dict,
            }
        ),
    )
    return True


async def async_setup_entry(hass: HomeAssistant, entry: HaWallConfigEntry) -> bool:
    if "github_token" in entry.options:  # older versions needed one; releases are public now
        hass.config_entries.async_update_entry(
            entry, options={k: v for k, v in entry.options.items() if k != "github_token"}
        )
    tablet = Tablet(hass, entry)
    logic = TabletLogic(hass, tablet, dict(entry.options))
    entry.runtime_data = HaWallData(tablet, logic)

    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    logic.start()
    entry.async_on_unload(logic.stop)
    entry.async_on_unload(entry.add_update_listener(_reload))
    return True


async def _reload(hass: HomeAssistant, entry: HaWallConfigEntry) -> None:
    await hass.config_entries.async_reload(entry.entry_id)


async def async_unload_entry(hass: HomeAssistant, entry: HaWallConfigEntry) -> bool:
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
