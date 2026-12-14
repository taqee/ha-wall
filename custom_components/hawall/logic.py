"""Background logic per tablet: charging 20-80, auto brightness, clock cards, offline alert.

Replaces the YAML automations in ha/. Each part runs only when its option is on.
"""

from __future__ import annotations

import logging
import math
import re
from datetime import timedelta
from typing import Any

from homeassistant.const import EVENT_HOMEASSISTANT_STARTED, STATE_ON
from homeassistant.core import CoreState, Event, HomeAssistant, State, callback
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.event import (
    async_call_later,
    async_track_state_change_event,
    async_track_time_interval,
)
from homeassistant.util import dt as dt_util

from .const import (
    CONF_ALERT_NOTIFY,
    CONF_CHARGE_HIGH,
    CONF_CHARGE_LOW,
    CONF_DOORBELL_CAMERA,
    CONF_DOORBELL_PATH,
    CONF_DOORBELL_SECONDS,
    CONF_DOORBELL_SENSOR,
    CONF_HUMIDITY,
    CONF_LIGHTS,
    CONF_MAX_BRIGHTNESS,
    CONF_MAX_LUX,
    CONF_MIN_BRIGHTNESS,
    CONF_OFFLINE_MINUTES,
    CONF_RELAY,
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
    S_BATTERY,
    S_CHANNEL,
    S_DASHBOARD,
    S_LIGHT,
)
from .tablet import Tablet

_LOGGER = logging.getLogger(__name__)

BAD = ("unavailable", "unknown")
STALE_SECONDS = 900  # app heartbeat is 5 min; 15 min silent = off / not reporting

COND_AR = {
    "sunny": "صافي",
    "clear-night": "صافي",
    "partlycloudy": "غائم جزئياً",
    "cloudy": "غائم",
    "rainy": "ممطر",
    "pouring": "مطر غزير",
    "lightning": "رعد",
    "lightning-rainy": "عواصف رعدية",
    "snowy": "ثلج",
    "snowy-rainy": "ثلج ومطر",
    "fog": "ضباب",
    "windy": "رياح",
    "windy-variant": "رياح",
    "hail": "حالوب",
    "exceptional": "طقس غير عادي",
}
# Default switch pool skips tablet relays and settings-type switches (same as the old YAML).
SWITCH_SKIP = re.compile(r"tablet_relay|display|alarm|brightness|enable|sync|_p_\d")
CLOCK_SWITCH_LABEL = "clock_switch"


def _num(state: State | None) -> float | None:
    if state is None or state.state in BAD:
        return None
    try:
        return float(state.state)
    except ValueError:
        return None


def _age(state: State | None) -> float:
    """Seconds since the state was last reported (inf if missing)."""
    if state is None or state.state in BAD:
        return math.inf
    ts = getattr(state, "last_reported", None) or state.last_updated
    return (dt_util.utcnow() - ts).total_seconds()


class TabletLogic:
    """Runs the enabled background features for one tablet."""

    def __init__(self, hass: HomeAssistant, tablet: Tablet, opts: dict[str, Any]) -> None:
        self.hass = hass
        self.t = tablet
        self.o = {**DEFAULTS, **opts}
        self._unsubs: list = []
        self._wait_start = None
        self._last_brightness: int | None = None
        self._last_cards: list | None = None
        self._cards_sent_at = None
        self._offline = False
        self._door_return = None  # cancel handle for the return-to-dashboard timer
        self._door_prev: str | None = None
        self._door_url: str | None = None

    def opt(self, key: str) -> Any:
        return self.o.get(key, DEFAULTS.get(key))

    # ---------------- lifecycle ----------------

    @callback
    def start(self) -> None:
        if self.hass.state is CoreState.running:
            self._start()
        else:
            self._wait_start = self.hass.bus.async_listen_once(
                EVENT_HOMEASSISTANT_STARTED, self._on_started
            )

    @callback
    def _on_started(self, _event: Event) -> None:
        self._wait_start = None
        self._start()

    @callback
    def stop(self) -> None:
        if self._door_return is not None:
            self._door_return()
            self._door_return = None
        if self._wait_start is not None:
            self._wait_start()
            self._wait_start = None
        for u in self._unsubs:
            u()
        self._unsubs.clear()

    @callback
    def _track(self, entity_ids: list[str | None], action) -> None:
        ids = [e for e in entity_ids if e]
        if ids:
            self._unsubs.append(async_track_state_change_event(self.hass, ids, action))

    @callback
    def _every(self, seconds: int, action) -> None:
        self._unsubs.append(async_track_time_interval(self.hass, action, timedelta(seconds=seconds)))

    @callback
    def _soon(self, seconds: float, action) -> None:
        self._unsubs.append(async_call_later(self.hass, seconds, action))

    @callback
    def _start(self) -> None:
        battery = self.t.entity_id(S_BATTERY)

        # Settings changed while the tablet was offline go out once it reconnects.
        self._track([self.t.entity_id(S_CHANNEL)], self._flush)
        self._every(60, self._flush)

        if self.opt(FEAT_CHARGING) and self.opt(CONF_RELAY):
            self._track([battery, self.opt(CONF_RELAY)], self._charging_event)
            self._every(600, self._charging)
            self._soon(5, self._charging)

        if self.opt(FEAT_BRIGHTNESS):
            self._track([self.t.entity_id(S_LIGHT)], self._brightness)
            self._soon(3, self._brightness)

        if self.opt(FEAT_CLOCK_CARDS):
            self._track([self.opt(CONF_WEATHER)], self._cards)
            self._every(120, self._cards)
            self._soon(4, self._cards)

        if self.opt(FEAT_OFFLINE):
            self._track([battery], self._offline_check)
            self._every(60, self._offline_check)

        if self.opt(FEAT_DOORBELL) and self.opt(CONF_DOORBELL_SENSOR):
            self._track([self.opt(CONF_DOORBELL_SENSOR)], self._doorbell)

    async def _flush(self, _arg=None) -> None:
        await self.t.flush_pending()

    # ---------------- charging 20-80 ----------------

    async def _charging_event(self, event: Event) -> None:
        # Relay coming back from unavailable (power cut / restart): re-assert after it settles.
        if event.data["entity_id"] == self.opt(CONF_RELAY):
            new = event.data.get("new_state")
            if new is None or new.state in BAD:
                return
        await self._charging()

    async def _charging(self, _now=None) -> None:
        relay = self.opt(CONF_RELAY)
        rs = self.hass.states.get(relay)
        if rs is None or rs.state in BAD:
            return
        bat = self.t.state(S_BATTERY)
        level = _num(bat)
        stale = level is None or _age(bat) > STALE_SECONDS
        low, high = int(self.opt(CONF_CHARGE_LOW)), int(self.opt(CONF_CHARGE_HIGH))

        want: str | None = None
        if stale or level <= low:  # type: ignore[operator]
            want = "on"  # no data from the tablet: charge, it may be flat
        elif level >= high:
            want = "off"
        if want and rs.state != want:
            _LOGGER.info("%s: battery %s%% -> relay %s", self.t.room, level, want)
            await self.hass.services.async_call(
                "switch", f"turn_{want}", {"entity_id": relay}, blocking=False
            )

    # ---------------- auto brightness ----------------

    async def _brightness(self, _arg=None) -> None:
        lux = _num(self.t.state(S_LIGHT))
        if lux is None or lux < 0:
            return
        lo = int(self.opt(CONF_MIN_BRIGHTNESS))
        hi = int(self.opt(CONF_MAX_BRIGHTNESS))
        full = max(float(self.opt(CONF_MAX_LUX)), 1.0)
        # Logarithmic like the eye: dark stays at min, bright rooms reach max.
        f = min(math.log10(lux + 1) / math.log10(full + 1), 1.0)
        level = round(lo + (hi - lo) * f)
        if self._last_brightness is not None and abs(level - self._last_brightness) < 3:
            return
        if await self.t.try_send("command_brightness", {"level": level}):
            self._last_brightness = level

    # ---------------- clock cards ----------------

    def _switch_pool(self) -> list[str]:
        if chosen := self.opt(CONF_SWITCHES):
            return list(chosen)
        ent_reg = er.async_get(self.hass)
        labeled = [
            e.entity_id
            for e in ent_reg.entities.values()
            if e.domain == "switch" and CLOCK_SWITCH_LABEL in e.labels
        ]
        if labeled:
            return labeled
        # Skip config/diagnostic switches (settings like ours, not real loads) and tablet relays.
        def is_load(eid: str) -> bool:
            if SWITCH_SKIP.search(eid):
                return False
            e = ent_reg.async_get(eid)
            return e is None or (e.entity_category is None and e.platform != DOMAIN)

        return [s for s in self.hass.states.async_entity_ids("switch") if is_load(s)]

    def _build_cards(self) -> list[dict[str, Any]]:
        cards: list[dict[str, Any]] = []

        if (w := self.opt(CONF_WEATHER)) and (ws := self.hass.states.get(w)) and ws.state not in BAD:
            temp = ws.attributes.get("temperature")
            hum = ws.attributes.get("humidity")
            sub = COND_AR.get(ws.state, ws.state)
            if isinstance(hum, (int, float)):
                sub += f" · الرطوبة {round(hum)}%"
            cards.append({
                "title": "الطقس",
                "value": str(round(temp)) if isinstance(temp, (int, float)) else "—",
                "unit": "°",
                "sub": sub,
                "icon": f"weather:{ws.state}",
            })

        t = _num(self.hass.states.get(self.opt(CONF_TEMPERATURE))) if self.opt(CONF_TEMPERATURE) else None
        h = _num(self.hass.states.get(self.opt(CONF_HUMIDITY))) if self.opt(CONF_HUMIDITY) else None
        if self.opt(CONF_TEMPERATURE) or self.opt(CONF_HUMIDITY):
            cards.append({
                "title": "داخل البيت",
                "value": str(round(t)) if t is not None else "—",
                "unit": "°",
                "extra": f"{round(h)}%" if h is not None else "",
                "sub": f"{self.t.room} · الحرارة والرطوبة",
                "icon": "home",
            })

        lights = self.opt(CONF_LIGHTS) or self.hass.states.async_entity_ids("light")
        lights_on = sum(1 for e in lights if self.hass.states.is_state(e, STATE_ON))
        switches_on = sum(1 for e in self._switch_pool() if self.hass.states.is_state(e, STATE_ON))
        total = lights_on + switches_on
        cards.append({
            "title": "الإضاءة والسويجات",
            "value": f"{total} شغّالة" if total else "كلها طافية",
            "sub": f"{lights_on} مصابيح · {switches_on} سويج",
            "icon": "bulb",
        })
        return cards

    async def _cards(self, _arg=None) -> None:
        cards = self._build_cards()
        now = dt_util.utcnow()
        # Send on change, and at least every 10 min (covers a tablet that was off).
        if (
            cards == self._last_cards
            and self._cards_sent_at is not None
            and (now - self._cards_sent_at).total_seconds() < 600
        ):
            return
        if await self.t.try_send("command_clock_cards", {"cards": cards}):
            self._last_cards = cards
            self._cards_sent_at = now

    # ---------------- offline alert ----------------

    async def _offline_check(self, _arg=None) -> None:
        limit = int(self.opt(CONF_OFFLINE_MINUTES)) * 60
        age = _age(self.t.state(S_BATTERY))
        nid = f"hawall_offline_{self.t.entry.entry_id}"
        who = f"تابلت {self.t.room}"
        if not self._offline and age > limit:
            self._offline = True
            mins = int(self.opt(CONF_OFFLINE_MINUTES))
            await self.hass.services.async_call(
                "persistent_notification", "create",
                {"notification_id": nid, "title": f"{who} طافي",
                 "message": f"ما بعث بيانات من {mins} دقيقة. شيك على الكهرباء أو الواي فاي."},
            )
            await self._notify_phone(f"{who} طافي", f"ما بعث بيانات من {mins} دقيقة.")
        elif self._offline and age < limit:
            self._offline = False
            await self.hass.services.async_call(
                "persistent_notification", "dismiss", {"notification_id": nid}
            )
            await self._notify_phone(None, f"{who} رجع يشتغل ✅")

    async def _notify_phone(self, title: str | None, message: str) -> None:
        svc = (self.opt(CONF_ALERT_NOTIFY) or "").strip()
        if not svc:
            return
        svc = svc.removeprefix("notify.")
        data: dict[str, Any] = {"message": message}
        if title:
            data["title"] = title
        try:
            await self.hass.services.async_call("notify", svc, data)
        except Exception as err:  # noqa: BLE001
            _LOGGER.warning("Offline alert via notify.%s failed: %s", svc, err)

    # ---------------- doorbell ----------------

    def _current_url(self) -> str | None:
        st = self.t.state(S_DASHBOARD)
        return st.attributes.get("url") if st is not None else None

    def _door_target(self, prev: str | None) -> str | None:
        if path := (self.opt(CONF_DOORBELL_PATH) or "").strip():
            return path
        cam = self.opt(CONF_DOORBELL_CAMERA)
        if not cam:
            return None
        # Camera pop-up over the current dashboard; the live stream runs only while it is open.
        base = (prev or "/lovelace/0").split("?", 1)[0].split("#", 1)[0]
        return f"{base}?more-info-entity-id={cam}"

    async def _doorbell(self, event: Event) -> None:
        old, new = event.data.get("old_state"), event.data.get("new_state")
        if new is None or new.state != STATE_ON or (old is not None and old.state == STATE_ON):
            return
        cur = self._current_url()
        # A second ring while the camera is up keeps the page we came from.
        prev = self._door_prev if self._door_return is not None else cur
        target = self._door_target(prev)
        if not target:
            return
        if not await self.t.try_send("command_url", {"url": target}):
            return
        _LOGGER.info("%s: doorbell -> %s", self.t.room, target)
        self._door_prev, self._door_url = prev, target
        if self._door_return is not None:
            self._door_return()
        self._door_return = async_call_later(
            self.hass, int(self.opt(CONF_DOORBELL_SECONDS)), self._doorbell_done
        )

    async def _doorbell_done(self, _now=None) -> None:
        self._door_return = None
        prev, target = self._door_prev, self._door_url
        cur = self._current_url() or ""
        # Go back only if the camera is still showing (a touch that closed it or moved away wins).
        showing = bool(target) and target in cur
        prev = prev or (target.split("?", 1)[0] if target and "?" in target else "/")
        if showing or not cur:
            await self.t.try_send("command_url", {"url": prev})
