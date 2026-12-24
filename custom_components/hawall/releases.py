"""Finds the newest HA Wall APK: GitHub releases and /config/www/ha-wall-<build>.apk.

CI publishes release "1.0.<N>" (older ones: "build-<N>") with asset ha-wall-<N>.apk, and the
app's versionName is "1.0.<N>". One shared, cached checker serves all tablets.
"""

from __future__ import annotations

import asyncio
import logging
import re
import time
from dataclasses import dataclass
from pathlib import Path

import aiohttp
from homeassistant.core import HomeAssistant
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.aiohttp_client import async_get_clientsession

from .const import DOMAIN, GITHUB_REPO

_LOGGER = logging.getLogger(__name__)

APK_RE = re.compile(r"^ha-wall-(\d+)\.apk$")
CACHE_SECONDS = 600


def build_number(version: str | None) -> int | None:
    """'1.0.37' -> 37, '9' -> 9 (last number in the string)."""
    if not version:
        return None
    nums = re.findall(r"\d+", str(version))
    return int(nums[-1]) if nums else None


def version_name(build: int) -> str:
    return f"1.0.{build}"


@dataclass
class Latest:
    build: int
    source: str  # "github" or "local"
    asset_url: str | None = None
    notes_url: str | None = None


class ReleaseChecker:
    def __init__(self, hass: HomeAssistant) -> None:
        self.hass = hass
        self.www = Path(hass.config.path("www"))
        self._cache: tuple[float, Latest | None] | None = None
        self._lock = asyncio.Lock()
        self.last_error: str | None = None

    @staticmethod
    def get(hass: HomeAssistant) -> ReleaseChecker:
        store = hass.data.setdefault(DOMAIN, {})
        if "releases" not in store:
            store["releases"] = ReleaseChecker(hass)
        return store["releases"]

    # ---------- local files ----------

    def _local_builds(self) -> dict[int, Path]:
        out: dict[int, Path] = {}
        if self.www.is_dir():
            for f in self.www.iterdir():
                if m := APK_RE.match(f.name):
                    out[int(m.group(1))] = f
        return out

    def local_path(self, build: int) -> Path:
        return self.www / f"ha-wall-{build}.apk"

    # ---------- GitHub ----------

    async def _github_latest(self) -> Latest | None:
        session = async_get_clientsession(self.hass)
        async with session.get(
            f"https://api.github.com/repos/{GITHUB_REPO}/releases/latest",
            headers={"Accept": "application/vnd.github+json"},
            timeout=aiohttp.ClientTimeout(total=20),
        ) as resp:
            if resp.status == 404:
                self.last_error = f"No release found on {GITHUB_REPO}"
                return None
            if resp.status in (403, 429):
                raise HomeAssistantError(f"GitHub rate limit reached (HTTP {resp.status}), trying again later")
            resp.raise_for_status()
            rel = await resp.json()
        build = build_number(rel.get("tag_name"))
        apk = next((a for a in rel.get("assets", []) if a.get("name", "").endswith(".apk")), None)
        if build is None or apk is None:
            return None
        return Latest(build, "github", apk["browser_download_url"], rel.get("html_url"))

    async def latest(self, force: bool = False) -> Latest | None:
        async with self._lock:
            if not force and self._cache and time.monotonic() - self._cache[0] < CACHE_SECONDS:
                return self._cache[1]
            best: Latest | None = None
            local = await self.hass.async_add_executor_job(self._local_builds)
            if local:
                best = Latest(max(local), "local")
            self.last_error = None
            try:
                gh = await self._github_latest()
                if gh and (best is None or gh.build > best.build):
                    best = gh
            except (aiohttp.ClientError, TimeoutError, HomeAssistantError) as err:
                self.last_error = str(err) or type(err).__name__
                # Normal for a Home Assistant without internet access, so not a warning.
                _LOGGER.debug("Checking GitHub releases failed: %s", err)
            self._cache = (time.monotonic(), best)
            return best

    async def ensure_local(self, latest: Latest) -> str:
        """Make sure ha-wall-<build>.apk is in /config/www; returns its /local/ path."""
        path = self.local_path(latest.build)
        async with self._lock:
            exists = await self.hass.async_add_executor_job(path.is_file)
            if not exists:
                if latest.source != "github" or not latest.asset_url:
                    raise HomeAssistantError(f"{path.name} not found in /config/www")
                session = async_get_clientsession(self.hass)
                async with session.get(latest.asset_url, timeout=aiohttp.ClientTimeout(total=300)) as resp:
                    resp.raise_for_status()
                    data = await resp.read()
                if len(data) < 100_000:
                    raise HomeAssistantError(f"Downloaded APK too small ({len(data)} bytes)")
                await self.hass.async_add_executor_job(self._store, path, data)
                _LOGGER.info("HA Wall: downloaded %s (%d bytes)", path.name, len(data))
        return f"/local/{path.name}"

    def _store(self, path: Path, data: bytes) -> None:
        self.www.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(".part")
        tmp.write_bytes(data)
        tmp.replace(path)
        # Keep only the newest APK so /config/www doesn't fill up.
        for f in self.www.iterdir():
            if f != path and APK_RE.match(f.name):
                f.unlink(missing_ok=True)
