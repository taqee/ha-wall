# HA Wall

[العربية](README.ar.md)

Turn an Android tablet into a Home Assistant wall panel. HA Wall has two parts that share one version number:

- **The app** (`ha-wall-<build>.apk`): a light kiosk browser for your dashboard. It reports the tablet's sensors to Home Assistant and takes commands from it. No Google services needed.
- **The integration** (`custom_components/hawall`, installed with HACS): settings, buttons and app updates for each tablet, plus battery care, auto brightness, clock cards and offline alerts without writing YAML.

## Features

**App**
- Full-screen dashboard that starts with the tablet, retries when the network drops and reloads itself if the page hangs.
- Idle clock with weather, room and lights cards, several backgrounds and a Christmas theme, in English or Arabic.
- Motion detection with the front camera. Frames are compared on the tablet and are never stored or sent.
- Wake by motion, touch or a hand wave over the light sensor, real screen-off, and a night window.
- Mic button for Assist, and an optional wake word handled by Home Assistant.
- Optional 2-digit PIN to keep small children off the dashboard. It is a child lock, not security.
- Sensors: battery, charging, temperature, Wi-Fi signal, motion, screen, light level, memory, thermal status and more.

**Integration**
- Number, switch, select, time and button entities for every app setting.
- App updates from Home Assistant's own update page.
- Keeps the battery between two levels with a smart plug or relay on the charger.
- Auto brightness from the tablet's light sensor.
- Doorbell camera pop-up when someone rings.
- Alert when a tablet stops reporting.

## Requirements

- Android 8 or newer with an up-to-date System WebView. Developed on Fire HD 10 (2021) tablets running LineageOS.
- Home Assistant 2025.3 or newer, with the Mobile App integration (part of the default config).

## Install

### 1. The app

1. Download `ha-wall-<build>.apk` from [Releases](https://github.com/taqee/ha-wall/releases/latest) and install it on the tablet.
2. In Home Assistant, open **Profile → Security** and create a long-lived access token.
3. In the app's settings enter your Home Assistant URL, the dashboard path (for example `/lovelace/0`), the token and a device name. Press **Test sensors**, then **Save & open** and sign in once.

The token stays on the tablet and is used to register it with Home Assistant and for the command and Assist connections. Use the local URL where you can. With plain `http://` the token is not encrypted on your network.

To open the settings again, tap the **bottom-right corner 5 times** within 3 seconds.

### 2. The integration

[![Open HACS](https://my.home-assistant.io/badges/hacs_repository.svg)](https://my.home-assistant.io/redirect/hacs_repository/?owner=taqee&repository=ha-wall&category=integration)

1. In HACS open **⋮ → Custom repositories**, add `https://github.com/taqee/ha-wall` with the type **Integration**, then download **HA Wall**.
2. Restart Home Assistant.
3. **Settings → Devices & services → Add integration → HA Wall**, choose the tablet's Mobile App device and name its room. Repeat for each tablet.

Without HACS: extract `hawall.zip` from the release into `/config/custom_components/hawall` and restart.

## Recommended tablet setup

- Set **Screen lock** to **None**.
- Make HA Wall the **Home app**, so it opens after every boot.
- With USB debugging on, these grant everything at once:

```bash
adb shell cmd package set-home-activity com.taqi.hawall/.KioskActivity
adb shell appops set com.taqi.hawall SYSTEM_ALERT_WINDOW allow
adb shell dumpsys deviceidle whitelist +com.taqi.hawall
adb shell dpm set-active-admin com.taqi.hawall/.AdminReceiver   # real screen-off
adb shell pm grant com.taqi.hawall android.permission.CAMERA
adb shell pm grant com.taqi.hawall android.permission.RECORD_AUDIO   # Assist, optional
```

To uninstall, first run `adb shell dpm remove-active-admin com.taqi.hawall/.AdminReceiver`.

## App updates

Each tablet has an **App** update entity. Pressing Install makes Home Assistant download the APK to `/config/www` and the tablet install it.

- Allow **Install unknown apps** for HA Wall on the tablet once. The first update asks for a tap on the tablet. On Android 12 and newer, later ones install by themselves.
- If Home Assistant has no internet access, put `ha-wall-<build>.apk` in `/config/www` yourself.
- Android only accepts updates signed with the same key, so an APK you build yourself can't update one from Releases.

## Commands in automations

```yaml
action: hawall.command
data:
  device_id: <your tablet>
  command: command_url
  data:
    url: /lovelace/cameras
```

| Command | Data |
|---|---|
| `command_screen_on`, `command_screen_off` | |
| `command_brightness` | `level`: 0 to 255, or -1 for the system setting |
| `command_url` | `url` |
| `command_reload` | |
| `command_zoom`, `command_font` | `level`: percent |
| `command_clock_text` | `text`: a line under the clock, empty clears it |
| `command_clock_theme` | `theme`: midnight, forest, plum, ember, christmas or auto; `snow`: true or false |
| `command_night` | `start`, `end`: HH:mm, an empty start turns it off |
| `command_assist` | |
| `command_setting` | any app setting; the names are the attributes of the **App Settings** sensor |
| `command_reboot` | needs root |
| any other text | shown on the tablet as a message |

The clock counts lights and switches that are on. To choose which switches count, pick them in the integration's options or give them the label `clock_switch`.

## Build it yourself

`gradle assembleRelease` with JDK 17 and Gradle 9.3. In a fork, add the secrets `KEYSTORE_B64` (your `.jks` file, base64) and `KEYSTORE_PASSWORD` and every change on `main` publishes a signed release.

Integration tests: `pip install pytest-homeassistant-custom-component && pytest tests/hawall`

## License

[MIT](LICENSE). The bundled fonts Outfit and IBM Plex Sans Arabic are under the SIL Open Font License.
