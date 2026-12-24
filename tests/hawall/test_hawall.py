from datetime import timedelta
from unittest.mock import patch
import pytest
from homeassistant.core import HomeAssistant
from homeassistant.helpers import device_registry as dr, entity_registry as er
from homeassistant.setup import async_setup_component
from homeassistant.util import dt as dt_util
from pytest_homeassistant_custom_component.common import MockConfigEntry, async_fire_time_changed, async_mock_service

WH = "abc123"


def set_app_version(hass, dev, version):
    ma = hass.config_entries.async_get_entry(next(iter(dev.config_entries)))
    hass.config_entries.async_update_entry(ma, data={**ma.data, "app_version": version})


class FakeNotify:
    def __init__(self): self.sent = []
    async def async_send_message(self, message="", **kw): self.sent.append((message, kw))


@pytest.fixture
async def tablet(hass: HomeAssistant):
    ma = MockConfigEntry(domain="mobile_app", data={"webhook_id": WH, "device_name": "Wall Tablet"}, title="Wall Tablet")
    ma.add_to_hass(hass)
    dev = dr.async_get(hass).async_get_or_create(config_entry_id=ma.entry_id, identifiers={("mobile_app", "dev1")}, name="Wall Tablet")
    reg = er.async_get(hass)
    for plat, key, eid in [("sensor", "battery_level", "kitchen_battery_level"), ("sensor", "light_level", "kitchen_light_level"), ("sensor", "app_settings", "kitchen_app_settings")]:
        reg.async_get_or_create(plat, "mobile_app", f"{WH}_{key}", suggested_object_id=eid, device_id=dev.id, config_entry=ma)
    hass.states.async_set("sensor.kitchen_battery_level", "50")
    hass.states.async_set("sensor.kitchen_light_level", "0")
    hass.states.async_set("sensor.kitchen_app_settings", "clock", {"brightness": 120, "clock_theme": "christmas", "clock_snow": True, "idle_clock": True, "night_start": "22:00", "night_end": "07:00", "zoom": 100})
    hass.states.async_set("switch.kitchen_tablet_relay", "off")
    hass.states.async_set("weather.home", "sunny", {"temperature": 18.4, "humidity": 40})
    hass.states.async_set("sensor.kitchen_temperature", "22.6")
    hass.states.async_set("sensor.kitchen_humidity", "45")
    hass.states.async_set("light.a", "on")
    hass.states.async_set("switch.lamp", "on")
    hass.config.components.add("mobile_app")
    fake = FakeNotify()
    hass.data["mobile_app"] = {"notify": fake, "push_channel": {WH: object()}}
    await async_setup_component(hass, "persistent_notification", {})
    return dev, fake


async def test_flow_and_entities(hass, tablet):
    dev, fake = tablet
    r = await hass.config_entries.flow.async_init("hawall", context={"source": "user"})
    assert r["step_id"] == "user"
    r = await hass.config_entries.flow.async_configure(r["flow_id"], {"device_id": dev.id, "room": "المطبخ"})
    assert r["step_id"] == "features"
    r = await hass.config_entries.flow.async_configure(r["flow_id"], {
        "relay": "switch.kitchen_tablet_relay", "charging_control": True, "charge_low": 20, "charge_high": 80,
        "clock_cards": True, "weather": "weather.home", "temperature": "sensor.kitchen_temperature", "humidity": "sensor.kitchen_humidity",
        "auto_brightness": True, "min_brightness": 15, "max_brightness": 255, "max_lux": 400,
        "offline_alert": True, "offline_minutes": 15})
    assert r["type"] == "create_entry", r
    await hass.async_block_till_done()
    entry = r["result"]

    states = {s.entity_id: s.state for s in hass.states.async_all() if "wall_tablet" in s.entity_id}
    print("\n".join(f"{k} = {v}" for k, v in sorted(states.items())))
    assert states["number.wall_tablet_brightness"] == "120"
    assert states["select.wall_tablet_clock_theme"] == "christmas"
    assert states["switch.wall_tablet_clock_snow_animation"] == "on"
    assert states["switch.wall_tablet_night_off"] == "on"
    assert states["time.wall_tablet_night_starts"] == "22:00:00"

    # setting -> command_setting to this webhook only
    await hass.services.async_call("number", "set_value", {"entity_id": "number.wall_tablet_brightness", "value": 200}, blocking=True)
    assert fake.sent[-1] == ("command_setting", {"target": [WH], "data": {"brightness": 200}})
    assert hass.states.get("number.wall_tablet_brightness").state == "200"
    await hass.services.async_call("switch", "turn_off", {"entity_id": "switch.wall_tablet_night_off"}, blocking=True)
    assert fake.sent[-1][1]["data"] == {"night_start": ""}
    await hass.services.async_call("button", "press", {"entity_id": "button.wall_tablet_screen_off"}, blocking=True)
    assert fake.sent[-1][0] == "command_screen_off"
    await hass.services.async_call("hawall", "command", {"device_id": dev.id, "command": "command_url", "data": {"url": "/x"}}, blocking=True)
    assert fake.sent[-1] == ("command_url", {"target": [WH], "data": {"url": "/x"}})

    # background logic after delays
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=10))
    await hass.async_block_till_done()
    msgs = [m for m, _ in fake.sent]
    assert "command_brightness" in msgs and "command_clock_cards" in msgs
    cards = [kw["data"]["cards"] for m, kw in fake.sent if m == "command_clock_cards"][-1]
    print(cards)
    assert cards[0]["value"] == "18" and cards[1]["value"] == "23" and cards[1]["extra"] == "45%"
    assert cards[2]["value"] == "2 شغّالة"
    bl = [kw["data"]["level"] for m, kw in fake.sent if m == "command_brightness"][-1]
    assert bl == 15

    # charging: low battery -> relay on
    turn_on = async_mock_service(hass, "switch", "turn_on")
    hass.states.async_set("sensor.kitchen_battery_level", "19")
    await hass.async_block_till_done()
    assert turn_on and turn_on[-1].data["entity_id"] == "switch.kitchen_tablet_relay"

    # offline alert: battery not reported for 20 min
    with patch("homeassistant.util.dt.utcnow", return_value=dt_util.utcnow() + timedelta(minutes=20)):
        async_fire_time_changed(hass, dt_util.utcnow() + timedelta(minutes=20))
        await hass.async_block_till_done()
    notes = hass.states.async_entity_ids("persistent_notification")
    from homeassistant.components import persistent_notification as pn
    assert any("hawall_offline" in k for k in pn._async_get_or_create_notifications(hass)), pn._async_get_or_create_notifications(hass)

    # feature switch -> options updated + reload
    await hass.services.async_call("switch", "turn_off", {"entity_id": "switch.wall_tablet_clock_cards"}, blocking=True)
    await hass.async_block_till_done()
    assert entry.options["clock_cards"] is False
    assert hass.states.get("switch.wall_tablet_clock_cards").state == "off"

    # options flow
    r = await hass.config_entries.options.async_init(entry.entry_id)
    r = await hass.config_entries.options.async_configure(r["flow_id"], {**entry.options, "charge_low": 90, "charge_high": 80})
    assert r["errors"] == {"charge_high": "charge_range"}

    assert await hass.config_entries.async_unload(entry.entry_id)


async def _setup(hass, dev, **opts):
    r = await hass.config_entries.flow.async_init("hawall", context={"source": "user"})
    r = await hass.config_entries.flow.async_configure(r["flow_id"], {"device_id": dev.id, "room": "المطبخ"})
    base = {"charging_control": False, "charge_low": 20, "charge_high": 80, "clock_cards": False,
            "auto_brightness": False, "min_brightness": 15, "max_brightness": 255, "max_lux": 400,
            "offline_alert": False, "offline_minutes": 15}
    r = await hass.config_entries.flow.async_configure(r["flow_id"], {**base, **opts})
    await hass.async_block_till_done()
    return r["result"]


async def test_update_from_local_apk(hass, tablet, tmp_path):
    dev, fake = tablet
    dr.async_get(hass).async_update_device(dev.id, sw_version="17")  # Android version, must be ignored
    set_app_version(hass, dev, "1.0.30")
    (tmp_path / "ha-wall-36.apk").write_bytes(b"x" * 200_000)
    from custom_components.hawall.releases import ReleaseChecker
    ReleaseChecker.get(hass).www = tmp_path
    await _setup(hass, dev)
    st = hass.states.get("update.wall_tablet_app")
    assert st.state == "on", st
    assert st.attributes["installed_version"] == "1.0.30" and st.attributes["latest_version"] == "1.0.36"
    await hass.services.async_call("update", "install", {"entity_id": "update.wall_tablet_app"}, blocking=True)
    assert fake.sent[-1] == ("command_update", {"target": [WH], "data": {"url": "/local/ha-wall-36.apk"}})
    assert hass.states.get("update.wall_tablet_app").attributes["in_progress"] is True
    # tablet restarts and re-registers with the new version
    set_app_version(hass, dev, "1.0.36")
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=11))
    await hass.async_block_till_done()
    st = hass.states.get("update.wall_tablet_app")
    assert st.state == "off" and st.attributes["in_progress"] is False


async def test_update_from_github(hass, tablet, tmp_path, aioclient_mock):
    dev, fake = tablet
    set_app_version(hass, dev, "1.0.9")
    from custom_components.hawall.releases import ReleaseChecker
    ReleaseChecker.get(hass).www = tmp_path
    (tmp_path / "ha-wall-5.apk").write_bytes(b"old")
    aioclient_mock.get("https://api.github.com/repos/taqee/ha-wall/releases/latest", json={
        "tag_name": "1.0.40", "html_url": "https://github.com/taqee/ha-wall/releases/tag/1.0.40",
        "assets": [{"name": "hawall.zip", "browser_download_url": "https://github.example/hawall.zip"},
                   {"name": "ha-wall-40.apk", "browser_download_url": "https://github.example/ha-wall-40.apk"}]})
    aioclient_mock.get("https://github.example/ha-wall-40.apk", content=b"A" * 300_000)
    await _setup(hass, dev)
    st = hass.states.get("update.wall_tablet_app")
    assert st.attributes["installed_version"] == "1.0.9" and st.attributes["latest_version"] == "1.0.40"
    await hass.services.async_call("update", "install", {"entity_id": "update.wall_tablet_app"}, blocking=True)
    assert fake.sent[-1][1]["data"] == {"url": "/local/ha-wall-40.apk"}
    assert (tmp_path / "ha-wall-40.apk").stat().st_size == 300_000
    assert not (tmp_path / "ha-wall-5.apk").exists()


async def test_doorbell(hass, tablet):
    dev, fake = tablet
    reg = er.async_get(hass)
    reg.async_get_or_create("sensor", "mobile_app", f"{WH}_dashboard", suggested_object_id="kitchen_dashboard", device_id=dev.id)
    url = "http://ha:8123/lovelace/0"
    hass.states.async_set("sensor.kitchen_dashboard", "ok", {"url": url})
    hass.states.async_set("binary_sensor.door_visitor", "off")
    entry = await _setup(hass, dev, doorbell=True, doorbell_sensor="binary_sensor.door_visitor",
                         doorbell_camera="camera.door_fluent", doorbell_seconds=60)
    assert hass.states.get("switch.wall_tablet_doorbell_camera").state == "on"
    hass.states.async_set("binary_sensor.door_visitor", "on")
    await hass.async_block_till_done()
    target = url + "?more-info-entity-id=camera.door_fluent"
    assert fake.sent[-1] == ("command_url", {"target": [WH], "data": {"url": target}})
    hass.states.async_set("sensor.kitchen_dashboard", "ok", {"url": target})
    n = len(fake.sent)
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=61))
    await hass.async_block_till_done()
    assert fake.sent[-1] == ("command_url", {"target": [WH], "data": {"url": url}})

    # second ring, but someone touched and went to another page -> no return
    hass.states.async_set("binary_sensor.door_visitor", "off")
    hass.states.async_set("sensor.kitchen_dashboard", "ok", {"url": url})
    hass.states.async_set("binary_sensor.door_visitor", "on")
    await hass.async_block_till_done()
    hass.states.async_set("sensor.kitchen_dashboard", "ok", {"url": "http://ha:8123/lovelace/lights"})
    n = len(fake.sent)
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=200))
    await hass.async_block_till_done()
    assert len(fake.sent) == n
    assert await hass.config_entries.async_unload(entry.entry_id)


async def test_offline_tablet(hass, tablet):
    dev, fake = tablet
    reg = er.async_get(hass)
    reg.async_get_or_create("sensor", "mobile_app", f"{WH}_command_channel", suggested_object_id="kitchen_command_channel", device_id=dev.id)
    hass.states.async_set("sensor.kitchen_command_channel", "subscribe failed")
    hass.data["mobile_app"]["push_channel"].clear()
    await _setup(hass, dev)
    assert hass.states.get("button.wall_tablet_screen_on").state == "unavailable"
    n = len(fake.sent)
    # setting is accepted and queued, no error
    await hass.services.async_call("select", "select_option", {"entity_id": "select.wall_tablet_clock_theme", "option": "ember"}, blocking=True)
    await hass.services.async_call("number", "set_value", {"entity_id": "number.wall_tablet_zoom", "value": 120}, blocking=True)
    assert len(fake.sent) == n
    from homeassistant.exceptions import HomeAssistantError
    with pytest.raises(HomeAssistantError, match="Command Channel: subscribe failed"):
        await hass.services.async_call("hawall", "command", {"device_id": dev.id, "command": "command_reload"}, blocking=True)
    # tablet reconnects -> queued settings go out in one message
    hass.data["mobile_app"]["push_channel"][WH] = object()
    hass.states.async_set("sensor.kitchen_command_channel", "connected")
    await hass.async_block_till_done()
    assert fake.sent[-1] == ("command_setting", {"target": [WH], "data": {"clock_theme": "ember", "zoom": 120}})
    assert hass.states.get("button.wall_tablet_screen_on").state != "unavailable"


async def test_device_reregistered(hass, tablet):
    """App registered again with a new webhook: commands follow the new registration."""
    dev, fake = tablet
    entry = await _setup(hass, dev)
    old_ma_id = next(iter(dev.config_entries))
    new_wh = "new456"
    ma2 = MockConfigEntry(domain="mobile_app", data={"webhook_id": new_wh, "device_name": "Wall Tablet"})
    ma2.add_to_hass(hass)
    dreg = dr.async_get(hass)
    dreg.async_update_device(dev.id, remove_config_entry_id=old_ma_id)
    # registry won't hold two devices with one identifier; simulate the new one with the same id
    other = dreg.async_get_or_create(config_entry_id=ma2.entry_id, identifiers={("mobile_app", "dev1")})
    hass.data["mobile_app"]["push_channel"][new_wh] = object()
    t = entry.runtime_data.tablet
    assert t.webhook_id == new_wh, (other.id, dev.id)
    await t.send("command_reload")
    assert fake.sent[-1] == ("command_reload", {"target": [new_wh]})


async def test_github_error_is_visible(hass, tablet, tmp_path, aioclient_mock):
    dev, fake = tablet
    from custom_components.hawall.releases import ReleaseChecker
    ReleaseChecker.get(hass).www = tmp_path
    aioclient_mock.get("https://api.github.com/repos/taqee/ha-wall/releases/latest", status=403)
    await _setup(hass, dev)
    st = hass.states.get("update.wall_tablet_app")
    assert "403" in st.attributes["release_summary"]


async def test_old_token_is_dropped(hass, tablet):
    dev, fake = tablet
    entry = MockConfigEntry(domain="hawall", data={"device_id": dev.id, "room": "Kitchen"},
                            options={"github_token": "x", "clock_cards": False})
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    assert entry.options == {"clock_cards": False}


async def test_english_cards(hass, tablet):
    dev, fake = tablet
    st = hass.states.get("sensor.kitchen_app_settings")
    hass.states.async_set("sensor.kitchen_app_settings", "clock", {**st.attributes, "clock_language": "en"})
    await _setup(hass, dev, clock_cards=True, weather="weather.home")
    assert hass.states.get("select.wall_tablet_clock_language").state == "en"
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=10))
    await hass.async_block_till_done()
    cards = [kw["data"]["cards"] for m, kw in fake.sent if m == "command_clock_cards"][-1]
    assert cards[0]["sub"] == "Sunny · Humidity 40%"
    assert cards[1]["value"] == "2 on" and cards[1]["sub"] == "1 lights · 1 switches"


def test_same_texts_in_both_languages():
    from custom_components.hawall.texts import _CONDITIONS, _TEXTS
    assert _TEXTS["en"].keys() == _TEXTS["ar"].keys()
    assert _CONDITIONS["en"].keys() == _CONDITIONS["ar"].keys()


async def test_update_failure_reported_by_tablet(hass, tablet, tmp_path):
    dev, fake = tablet
    set_app_version(hass, dev, "1.0.30")
    reg = er.async_get(hass)
    reg.async_get_or_create("sensor", "mobile_app", f"{WH}_dashboard", suggested_object_id="kitchen_dashboard", device_id=dev.id)
    hass.states.async_set("sensor.kitchen_dashboard", "loaded", {"url": "/", "update_result": ""})
    (tmp_path / "ha-wall-44.apk").write_bytes(b"x" * 200_000)
    from custom_components.hawall.releases import ReleaseChecker
    ReleaseChecker.get(hass).www = tmp_path
    await _setup(hass, dev)
    await hass.services.async_call("update", "install", {"entity_id": "update.wall_tablet_app"}, blocking=True)
    assert hass.states.get("update.wall_tablet_app").attributes["in_progress"] is True
    hass.states.async_set("sensor.kitchen_dashboard", "loaded", {"url": "/", "update_result": "Update needs root (su), or the APK was rejected"})
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=11))
    await hass.async_block_till_done()
    st = hass.states.get("update.wall_tablet_app")
    assert st.attributes["in_progress"] is False
    assert "needs root" in st.attributes["release_summary"]



async def test_version_from_app_started_sensor(hass, tablet):
    """Registration still says 34 (update_registration didn't get through), the app says 46."""
    dev, fake = tablet
    set_app_version(hass, dev, "1.0.34")
    er.async_get(hass).async_get_or_create("sensor", "mobile_app", f"{WH}_app_started", suggested_object_id="kitchen_app_started", device_id=dev.id)
    hass.states.async_set("sensor.kitchen_app_started", "2026-12-14T15:24:50+00:00", {"app_version": "1.0.46"})
    entry = await _setup(hass, dev)
    assert entry.runtime_data.tablet.app_version == "1.0.46"
    assert hass.states.get("update.wall_tablet_app").attributes["installed_version"] == "1.0.46"
