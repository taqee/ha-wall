"""Update entity: installed app build (from the mobile_app device) vs newest APK; Install = OTA via root."""

from __future__ import annotations

import time
from datetime import timedelta
from typing import Any

from homeassistant.components.update import UpdateEntity, UpdateEntityFeature
from homeassistant.core import Event, HomeAssistant, callback
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers import device_registry as dr
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .entity import HaWallEntity
from .releases import Latest, ReleaseChecker, build_number, version_name

SCAN_INTERVAL = timedelta(minutes=30)
INSTALL_TIMEOUT = 600  # seconds to wait for the tablet to report the new version


async def async_setup_entry(hass: HomeAssistant, entry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    async_add_entities([AppUpdate(entry)], update_before_add=True)


class AppUpdate(HaWallEntity, UpdateEntity):
    _attr_should_poll = True
    _attr_supported_features = UpdateEntityFeature.INSTALL | UpdateEntityFeature.PROGRESS
    _attr_title = "HA Wall"

    def __init__(self, entry) -> None:
        super().__init__(entry, "app_update")
        self._latest: Latest | None = None
        self._installing_since: float | None = None
        self._installing_build: int | None = None

    async def async_added_to_hass(self) -> None:
        @callback
        def _device_updated(event: Event) -> None:
            if event.data.get("device_id") == self.tablet.device_id:
                if self._installing_build is not None and (self._installed_build() or 0) >= self._installing_build:
                    self._installing_since = None
                    self._installing_build = None
                self.async_write_ha_state()

        self.async_on_remove(self.hass.bus.async_listen(dr.EVENT_DEVICE_REGISTRY_UPDATED, _device_updated))

    def _installed_build(self) -> int | None:
        dev = self.tablet.device
        return build_number(dev.sw_version) if dev else None

    async def async_update(self) -> None:
        self._latest = await ReleaseChecker.get(self.hass).latest()
        if self._installing_since and time.monotonic() - self._installing_since > INSTALL_TIMEOUT:
            self._installing_since = None
            self._installing_build = None

    @property
    def installed_version(self) -> str | None:
        b = self._installed_build()
        return version_name(b) if b is not None else None

    @property
    def latest_version(self) -> str | None:
        if self._latest is None:
            return self.installed_version  # nothing newer known
        installed = self._installed_build() or 0
        return version_name(max(self._latest.build, installed))

    @property
    def release_url(self) -> str | None:
        return self._latest.notes_url if self._latest else None

    @property
    def release_summary(self) -> str | None:
        # Shown in the update dialog, so a bad token isn't a silent "Up-to-date".
        if err := ReleaseChecker.get(self.hass).last_error:
            return f"⚠️ {err}"
        return None

    @property
    def in_progress(self) -> bool:
        return self._installing_since is not None

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        checker = ReleaseChecker.get(self.hass)
        return {
            "source": self._latest.source if self._latest else None,
            "last_error": checker.last_error,
        }

    async def async_install(self, version: str | None, backup: bool, **kwargs: Any) -> None:
        checker = ReleaseChecker.get(self.hass)
        latest = await checker.latest(force=True)
        if latest is None:
            raise HomeAssistantError("No APK found (GitHub release or /config/www/ha-wall-<build>.apk)")
        if version and build_number(version) != latest.build:
            raise HomeAssistantError(f"Only the newest build ({version_name(latest.build)}) can be installed")
        self._latest = latest
        self._installing_since = time.monotonic()
        self._installing_build = latest.build
        self.async_write_ha_state()
        try:
            path = await checker.ensure_local(latest)
            # The tablet downloads it from HA and installs with root, then the app restarts
            # and re-registers, which updates the device's sw_version.
            await self.tablet.send("command_update", {"url": path})
        except Exception:
            self._installing_since = None
            self._installing_build = None
            self.async_write_ha_state()
            raise
