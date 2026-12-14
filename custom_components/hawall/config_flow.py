"""Config flow: pick a tablet's mobile_app device, then its relay / room sensors / features."""

from __future__ import annotations

from typing import Any

import voluptuous as vol
from homeassistant.config_entries import (
    ConfigEntry,
    ConfigFlow,
    ConfigFlowResult,
    OptionsFlow,
)
from homeassistant.core import callback
from homeassistant.helpers import device_registry as dr
from homeassistant.helpers import selector as sel

from .const import (
    CONF_ALERT_NOTIFY,
    CONF_CHARGE_HIGH,
    CONF_CHARGE_LOW,
    CONF_DEVICE_ID,
    CONF_DOORBELL_CAMERA,
    CONF_DOORBELL_PATH,
    CONF_DOORBELL_SECONDS,
    CONF_DOORBELL_SENSOR,
    CONF_GITHUB_TOKEN,
    CONF_HUMIDITY,
    CONF_LIGHTS,
    CONF_MAX_BRIGHTNESS,
    CONF_MAX_LUX,
    CONF_MIN_BRIGHTNESS,
    CONF_OFFLINE_MINUTES,
    CONF_RELAY,
    CONF_ROOM,
    CONF_SWITCHES,
    CONF_TEMPERATURE,
    CONF_WEATHER,
    DEFAULTS,
    DOMAIN,
    FEAT_BRIGHTNESS,
    FEAT_CHARGING,
    FEAT_CLOCK_CARDS,
    FEAT_DOORBELL,
    FEAT_OFFLINE,
    MOBILE_APP,
)
from .tablet import device_entry_ids

OPTIONAL_ENTITIES = (CONF_DOORBELL_SENSOR, CONF_DOORBELL_CAMERA, CONF_DOORBELL_PATH, CONF_RELAY, CONF_TEMPERATURE, CONF_HUMIDITY, CONF_WEATHER, CONF_LIGHTS, CONF_SWITCHES)


def _number(lo: float, hi: float, step: float = 1, unit: str | None = None) -> sel.NumberSelector:
    cfg = sel.NumberSelectorConfig(min=lo, max=hi, step=step, mode=sel.NumberSelectorMode.BOX)
    if unit:
        cfg["unit_of_measurement"] = unit
    return sel.NumberSelector(cfg)


def _entity(domain: str, device_class: str | None = None, multiple: bool = False) -> sel.EntitySelector:
    cfg: dict[str, Any] = {"domain": domain, "multiple": multiple}
    if device_class:
        cfg["device_class"] = device_class
    return sel.EntitySelector(sel.EntitySelectorConfig(**cfg))


def options_schema(cur: dict[str, Any]) -> vol.Schema:
    """Same form for first setup and for Configure (options)."""

    def v(key: str) -> Any:
        return cur.get(key, DEFAULTS.get(key))

    def opt(key: str) -> vol.Optional:
        # suggested_value (not default) so a cleared field stays cleared
        return vol.Optional(key, description={"suggested_value": cur.get(key)})

    return vol.Schema(
        {
            # Charging 20-80 via a smart relay on the charger
            opt(CONF_RELAY): _entity("switch"),
            vol.Required(FEAT_CHARGING, default=v(FEAT_CHARGING)): bool,
            vol.Required(CONF_CHARGE_LOW, default=v(CONF_CHARGE_LOW)): _number(5, 95, unit="%"),
            vol.Required(CONF_CHARGE_HIGH, default=v(CONF_CHARGE_HIGH)): _number(10, 100, unit="%"),
            # Clock cards
            vol.Required(FEAT_CLOCK_CARDS, default=v(FEAT_CLOCK_CARDS)): bool,
            opt(CONF_WEATHER): _entity("weather"),
            opt(CONF_TEMPERATURE): _entity("sensor", "temperature"),
            opt(CONF_HUMIDITY): _entity("sensor", "humidity"),
            opt(CONF_LIGHTS): _entity("light", multiple=True),
            opt(CONF_SWITCHES): _entity("switch", multiple=True),
            # Auto brightness from the tablet's light sensor
            vol.Required(FEAT_BRIGHTNESS, default=v(FEAT_BRIGHTNESS)): bool,
            vol.Required(CONF_MIN_BRIGHTNESS, default=v(CONF_MIN_BRIGHTNESS)): _number(0, 255),
            vol.Required(CONF_MAX_BRIGHTNESS, default=v(CONF_MAX_BRIGHTNESS)): _number(0, 255),
            vol.Required(CONF_MAX_LUX, default=v(CONF_MAX_LUX)): _number(50, 5000, 10, "lx"),
            # Offline alert
            vol.Required(FEAT_OFFLINE, default=v(FEAT_OFFLINE)): bool,
            vol.Required(CONF_OFFLINE_MINUTES, default=v(CONF_OFFLINE_MINUTES)): _number(5, 240, unit="min"),
            opt(CONF_ALERT_NOTIFY): sel.TextSelector(),
            # Doorbell: show the camera on this tablet when someone rings
            vol.Required(FEAT_DOORBELL, default=v(FEAT_DOORBELL)): bool,
            opt(CONF_DOORBELL_SENSOR): _entity("binary_sensor"),
            opt(CONF_DOORBELL_CAMERA): _entity("camera"),
            opt(CONF_DOORBELL_PATH): sel.TextSelector(),
            vol.Required(CONF_DOORBELL_SECONDS, default=v(CONF_DOORBELL_SECONDS)): _number(15, 600, unit="s"),
            # App updates from GitHub releases (one token is enough for all tablets)
            opt(CONF_GITHUB_TOKEN): sel.TextSelector(sel.TextSelectorConfig(type=sel.TextSelectorType.PASSWORD)),
        }
    )


def clean(user_input: dict[str, Any]) -> dict[str, Any]:
    out = dict(user_input)
    for k in (CONF_CHARGE_LOW, CONF_CHARGE_HIGH, CONF_MIN_BRIGHTNESS, CONF_MAX_BRIGHTNESS, CONF_MAX_LUX, CONF_OFFLINE_MINUTES, CONF_DOORBELL_SECONDS):
        if k in out:
            out[k] = int(out[k])
    for k in OPTIONAL_ENTITIES + (CONF_ALERT_NOTIFY, CONF_GITHUB_TOKEN):
        if not out.get(k):
            out.pop(k, None)
    return out


def _check(user_input: dict[str, Any]) -> dict[str, str]:
    if int(user_input[CONF_CHARGE_LOW]) >= int(user_input[CONF_CHARGE_HIGH]):
        return {CONF_CHARGE_HIGH: "charge_range"}
    if int(user_input[CONF_MIN_BRIGHTNESS]) > int(user_input[CONF_MAX_BRIGHTNESS]):
        return {CONF_MAX_BRIGHTNESS: "brightness_range"}
    return {}


class HaWallConfigFlow(ConfigFlow, domain=DOMAIN):
    VERSION = 1

    def __init__(self) -> None:
        self._data: dict[str, Any] = {}

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            dev = dr.async_get(self.hass).async_get(user_input[CONF_DEVICE_ID])
            if dev is None or not any(
                (e := self.hass.config_entries.async_get_entry(eid)) and e.domain == MOBILE_APP
                for eid in device_entry_ids(dev)
            ):
                errors[CONF_DEVICE_ID] = "not_mobile_app"
            else:
                await self.async_set_unique_id(dev.id)
                self._abort_if_unique_id_configured()
                self._data = {
                    CONF_DEVICE_ID: dev.id,
                    CONF_ROOM: user_input[CONF_ROOM].strip(),
                }
                return await self.async_step_features()

        return self.async_show_form(
            step_id="user",
            data_schema=vol.Schema(
                {
                    vol.Required(CONF_DEVICE_ID): sel.DeviceSelector(
                        sel.DeviceSelectorConfig(integration=MOBILE_APP)
                    ),
                    vol.Required(CONF_ROOM): sel.TextSelector(),
                }
            ),
            errors=errors,
        )

    async def async_step_features(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            errors = _check(user_input)
            if not errors:
                return self.async_create_entry(
                    title=self._data[CONF_ROOM], data=self._data, options=clean(user_input)
                )
        return self.async_show_form(
            step_id="features",
            data_schema=options_schema(user_input or {}),
            errors=errors,
        )

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: ConfigEntry) -> OptionsFlow:
        return HaWallOptionsFlow()


class HaWallOptionsFlow(OptionsFlow):
    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            errors = _check(user_input)
            if not errors:
                return self.async_create_entry(data=clean(user_input))
        return self.async_show_form(
            step_id="init",
            data_schema=options_schema(user_input or dict(self.config_entry.options)),
            errors=errors,
        )
