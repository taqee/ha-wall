"""Texts shown on the tablet's clock cards and in alerts, in the clock's language."""

from __future__ import annotations

from typing import Any

_TEXTS: dict[str, dict[str, str]] = {
    "en": {
        "weather": "Weather",
        "humidity": "Humidity {n}%",
        "indoors": "Indoors",
        "temp_hum": "temperature and humidity",
        "lights_switches": "Lights and switches",
        "n_on": "{n} on",
        "all_off": "All off",
        "counts": "{lights} lights · {switches} switches",
        "offline_title": "{room} tablet is offline",
        "offline_message": "No data for {n} minutes. Check its power and Wi-Fi.",
        "online": "{room} tablet is back online ✅",
        "press_update": "Tap Update on the {room} tablet's screen",
        "not_connected": (
            "{room} tablet is not connected to Home Assistant (Command Channel: {status}). Check that "
            "the app is running, or use 'Re-register device in HA' in its settings."
        ),
    },
    "ar": {
        "weather": "الطقس",
        "humidity": "الرطوبة {n}%",
        "indoors": "داخل البيت",
        "temp_hum": "الحرارة والرطوبة",
        "lights_switches": "الإضاءة والسويجات",
        "n_on": "{n} شغّالة",
        "all_off": "كلها طافية",
        "counts": "{lights} مصابيح · {switches} سويج",
        "offline_title": "تابلت {room} طافي",
        "offline_message": "ما بعث بيانات من {n} دقيقة. شيك على الكهرباء أو الواي فاي.",
        "online": "تابلت {room} رجع يشتغل ✅",
        "press_update": "اضغط Update على شاشة تابلت {room}",
        "not_connected": (
            "تابلت {room} مو متصل بـ HA هسه (Command Channel: {status}). "
            "شيك إن التطبيق شغال ومسجل دخول، أو دوس Re-register device in HA بإعداداته."
        ),
    },
}

_CONDITIONS: dict[str, dict[str, str]] = {
    "en": {
        "sunny": "Sunny",
        "clear-night": "Clear",
        "partlycloudy": "Partly cloudy",
        "cloudy": "Cloudy",
        "rainy": "Rain",
        "pouring": "Heavy rain",
        "lightning": "Lightning",
        "lightning-rainy": "Thunderstorms",
        "snowy": "Snow",
        "snowy-rainy": "Sleet",
        "fog": "Fog",
        "windy": "Windy",
        "windy-variant": "Windy",
        "hail": "Hail",
        "exceptional": "Unusual weather",
    },
    "ar": {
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
    },
}


def text(language: str, key: str, **values: Any) -> str:
    return _TEXTS[language][key].format(**values)


def condition(language: str, state: str) -> str:
    return _CONDITIONS[language].get(state, state)
