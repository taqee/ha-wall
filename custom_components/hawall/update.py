"""Update entity: installed HA Wall build vs the newest APK; Install = OTA on the tablet."""

from __future__ import annotations

import time
from datetime import timedelta
from typing import Any

from homeassistant.components.update import UpdateEntity, UpdateEntityFeature
from homeassistant.core import HomeAssistant, callback
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback
from homeassistant.helpers.event import async_track_time_interval

from .const import S_DASHBOARD
from .entity import HaWallEntity
from .releases import Latest, ReleaseChecker, build_number, version_name

SCAN_INTERVAL = timedelta(minutes=30)
INSTALL_TIMEOUT = 600  # seconds to wait for the tablet to come back with the new build
WATCH_EVERY = timedelta(seconds=10)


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
        self._install_error: str | None = None
        self._unwatch = None

    async def async_will_remove_from_hass(self) -> None:
        self._stop_watch()

    def _installed_build(self) -> int | None:
        return build_number(self.tablet.app_version)

    def _tablet_update_result(self) -> str:
        st = self.tablet.state(S_DASHBOARD)
        return str(st.attributes.get("update_result") or "") if st is not None else ""

    async def async_update(self) -> None:
        self._latest = await ReleaseChecker.get(self.hass).latest()

    # ---- state ----

    @property
    def installed_version(self) -> str | None:
        b = self._installed_build()
        return version_name(b) if b is not None else None

    @property
    def latest_version(self) -> str | None:
        if self._latest is None:
            return self.installed_version  # nothing newer known
        return version_name(max(self._latest.build, self._installed_build() or 0))

    @property
    def release_url(self) -> str | None:
        return self._latest.notes_url if self._latest else None

    @property
    def release_summary(self) -> str | None:
        # Shown in the update dialog, so a failure isn't a silent "Up-to-date" or endless spinner.
        if self._install_error:
            return f"⚠️ {self._install_error}"
        if self.in_progress and self._tablet_update_result().startswith("waiting"):
            return "👆 " + self.tablet.text("press_update", room=self.tablet.room)
        if err := ReleaseChecker.get(self.hass).last_error:
            return f"⚠️ {err}"
        return None

    @property
    def in_progress(self) -> bool:
        return self._installing_since is not None

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {
            "source": self._latest.source if self._latest else None,
            "last_error": self._install_error or ReleaseChecker.get(self.hass).last_error,
        }

    # ---- install ----

    async def async_install(self, version: str | None, backup: bool, **kwargs: Any) -> None:
        checker = ReleaseChecker.get(self.hass)
        latest = await checker.latest(force=True)
        if latest is None:
            raise HomeAssistantError("No APK found (GitHub release or /config/www/ha-wall-<build>.apk)")
        if version and build_number(version) != latest.build:
            raise HomeAssistantError(f"Only the newest build ({version_name(latest.build)}) can be installed")
        if not self.tablet.connected:
            raise HomeAssistantError(self.tablet.text("not_connected", room=self.tablet.room, status=self.tablet.channel_status()))
        self._latest = latest
        self._install_error = None
        self._installing_since = time.monotonic()
        self._installing_build = latest.build
        self.async_write_ha_state()
        try:
            path = await checker.ensure_local(latest)
            # The tablet downloads it from HA and installs it, then the app restarts
            # and re-registers with the new app_version.
            await self.tablet.send("command_update", {"url": path})
        except Exception as err:
            self._finish(f"Install failed: {err}")
            raise
        self._stop_watch()
        self._unwatch = async_track_time_interval(self.hass, self._watch, WATCH_EVERY)

    async def _watch(self, _now=None) -> None:
        if (self._installed_build() or 0) >= (self._installing_build or 0):
            self._finish(None)
            return
        result = self._tablet_update_result()
        if result and result not in ("installing", "Update installed") and not result.startswith("waiting"):
            self._finish(f"{self.tablet.room}: {result}")  # e.g. no root, download failed
            return
        if time.monotonic() - (self._installing_since or 0) > INSTALL_TIMEOUT:
            self._finish(f"{self.tablet.room} didn't come back with {version_name(self._installing_build or 0)} in 10 min")

    @callback
    def _finish(self, error: str | None) -> None:
        self._stop_watch()
        self._installing_since = None
        self._installing_build = None
        self._install_error = error
        self.async_write_ha_state()

    @callback
    def _stop_watch(self) -> None:
        if self._unwatch is not None:
            self._unwatch()
            self._unwatch = None
