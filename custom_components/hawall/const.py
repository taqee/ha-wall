"""Constants for the HA Wall integration."""

DOMAIN = "hawall"
MOBILE_APP = "mobile_app"

CONF_DEVICE_ID = "device_id"
CONF_ROOM = "room"

# Options
CONF_RELAY = "relay"
CONF_CHARGE_LOW = "charge_low"
CONF_CHARGE_HIGH = "charge_high"
CONF_MIN_BRIGHTNESS = "min_brightness"
CONF_MAX_BRIGHTNESS = "max_brightness"
CONF_MAX_LUX = "max_lux"
CONF_WEATHER = "weather"
CONF_TEMPERATURE = "temperature"
CONF_HUMIDITY = "humidity"
CONF_LIGHTS = "lights"
CONF_SWITCHES = "switches"
CONF_OFFLINE_MINUTES = "offline_minutes"
CONF_ALERT_NOTIFY = "alert_notify"
CONF_GITHUB_TOKEN = "github_token"

GITHUB_REPO = "taqee/ha-wall"

# Feature flags (options, also exposed as switches)
FEAT_CHARGING = "charging_control"
FEAT_BRIGHTNESS = "auto_brightness"
FEAT_CLOCK_CARDS = "clock_cards"
FEAT_OFFLINE = "offline_alert"
FEATURES = (FEAT_CHARGING, FEAT_BRIGHTNESS, FEAT_CLOCK_CARDS, FEAT_OFFLINE)

DEFAULTS = {
    FEAT_CHARGING: True,
    FEAT_BRIGHTNESS: False,
    FEAT_CLOCK_CARDS: True,
    FEAT_OFFLINE: True,
    CONF_CHARGE_LOW: 20,
    CONF_CHARGE_HIGH: 80,
    CONF_MIN_BRIGHTNESS: 15,
    CONF_MAX_BRIGHTNESS: 255,
    CONF_MAX_LUX: 400,
    CONF_OFFLINE_MINUTES: 15,
}

# Sensors the app reports (mobile_app unique_id = "<webhook_id>_<key>")
S_BATTERY = "battery_level"
S_LIGHT = "light_level"
S_SETTINGS = "app_settings"

CLOCK_THEMES = ["auto", "midnight", "forest", "plum", "ember", "christmas"]
KEEPALIVE_MODES = ["off", "screen_on", "always"]

SERVICE_COMMAND = "command"
