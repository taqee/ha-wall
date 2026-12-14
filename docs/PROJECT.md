# HA Wall — ملخص المشروع الكامل

> آخر تحديث: 14 كانون الأول 2026 · التابلتات صارت على **LineageOS 24**، والتطبيق تحوّل من GeckoView لـ **System WebView**
> المستودع: `github.com/taqee/ha-wall` (private)

هذا الملف يجمع كل الشغل اللي صار على المشروع: ليش بدأ، شنو يسوي التطبيق، شلون ينبني وينصب، إعدادات Home Assistant والشبكة، والمشاكل اللي انحلت ودروسها. أي شخص (أو أي محادثة جديدة) يكدر يكمل الشغل من هنا.

---

## 1) المشكلة الأصلية

- تابلتات **Amazon Fire HD 10 (2021)** معلّقة على الحائط كلوحات تحكم Home Assistant.
- تطبيق HA الرسمي وFully Kiosk يعتمدون على **Android System WebView** مال Fire OS، وأمازون ما تحدّثه، ولا يمكن تبديله بـ WebView مال غوغل.
- النتيجة: تصفح ثقيل، فصل وانقطاع، وتأخير بالاستجابة.
- المطلوب: لانشر خاص يعتمد محرك متصفح حديث مستقل، ويبعث **سنسرات البطارية** لـ HA حتى نتحكم بالشحن (التابلت على الحائط مربوط شاحن بريلي).
- **كانون الأول 2026:** انفتح الـ bootloader وانصب **LineageOS 24** (أندرويد 16) بدون خدمات غوغل، وبيه WebView حديث مبني على Chromium. فرجع التطبيق يستخدم WebView النظام وانشال GeckoView.

## 2) الحل باختصار

تطبيق Android اسمه **HA Wall** (`com.taqi.hawall`):
- يعرض الداشبورد بـ **System WebView** مال LineageOS (Chromium)، بدون أي اعتماد على GMS / Play Services.
- يسجّل نفسه بـ HA كجهاز **Mobile App** (نفس آلية التطبيق الرسمي) ويبعث سنسرات.
- كشف حركة بالكاميرا الأمامية + إطفاء شاشة حقيقي.
- يستقبل أوامر من HA عن طريق `notify.mobile_app_*`.
- يمنع نوم الواي فاي (Wi-Fi keep-alive).

---

## 3) الأجهزة والبيئة

| الشي | التفاصيل |
|---|---|
| التابلت | Fire HD 10 (2021) — `trona`، MediaTek MT8183، arm64 |
| النظام | **LineageOS 24** (أندرويد 16)، bootloader مفتوح، root متوفر (مو مطلوب للتطبيق)، **بدون خدمات غوغل** |
| WebView | WebView مال LineageOS (`com.android.webview`، Chromium)، يتحدث وي تحديثات الروم |
| التابلتات | المطبخ، غرفة النوم، الصالة — عناوين `10.0.9.19–10.0.9.22` |
| الراوتر | MikroTik CHR (`[admin@CHR Router]`)، WAN عبر PPPoE |
| الـ AP | Grandstream **GWN7670** (Wi-Fi 7)، مُدار من GDMS Networking (gdms.cloud) |
| الشحن | ريلي لكل تابلت (ESPHome) — `restore_mode` يرجع **On** بعد رجوع الكهرباء |

---

## 4) مميزات التطبيق

### العرض (Kiosk)
- شاشة كاملة، زر Back ما يطلع من التطبيق (يرجع داخل HA بس).
- إعادة محاولة تلقائية عند فشل التحميل (5 ثواني تتضاعف لحد دقيقة)، وإعادة تحميل فور رجوع الشبكة.
- إذا مات renderer process مال WebView (crash أو نقص رام) يعيد بناء الـ WebView (`onRenderProcessGone`).
- Reload كامل كل N ساعة (افتراضي 12).
- يشتغل وي الـ boot، ومسجّل كـ Home launcher.
- يطلع فوك شاشة القفل.
- **الإعدادات المخفية:** 5 ضغطات على **الزاوية اليمين التحتانية** خلال 3 ثواني.

### السنسرات (تطلع بـ HA تحت Mobile App)
| unique_id | النوع | ملاحظة |
|---|---|---|
| `battery_level` | sensor % | device_class battery |
| `battery_state` | sensor | charging / discharging / full / not_charging |
| `is_charging` | binary_sensor | battery_charging |
| `charger_type` | sensor | ac / usb / wireless / none |
| `battery_temperature` | sensor °C | |
| `battery_health` | sensor | good / overheat / … |
| `wifi_signal_strength` | sensor dBm | |
| `motion` | binary_sensor | من الكاميرا، يرجع off بعد 30 ثانية؛ attribute `camera` يبين حالة الكاميرا |
| `screen_on` | binary_sensor | attributes: `dimmed`, `full_off_available` |
| `command_channel` | sensor | connected / disconnected؛ attribute `webview` = حزمة ونسخة WebView |
| `dashboard` | sensor | loaded / loading / error؛ attributes: `url`, `renderer_crashes` |
| `light_level` | sensor lx | حساس الإضاءة؛ push فوري إذا تغيّر >30٪ و>5lx، أقصى مرة كل 30 ثانية |
| `memory_free` | sensor MB | attributes: `total_mb`, `low_memory` |
| `thermal_status` | sensor | `PowerManager.currentThermalStatus`؛ attribute `headroom` |
| `last_boot` | sensor timestamp | |
| `app_started` | sensor timestamp | |

- السنسرات الإضافية (مستوحاة من Fully Kiosk) تنقرا بس وقت الإرسال، فما تاخذ رام؛ الوحيد اللي يسمع بشكل مستمر هو حساس الإضاءة.
- تتحدث فوراً وي أي تغيير بالشحن/النسبة/الحركة/حالة الداشبورد، + heartbeat كل 5 دقايق، + بعد رجوع الشبكة.
- التوكن يُستخدم بس للتسجيل الأول؛ بعدها كلشي عبر webhook الجهاز. إذا انمسح الجهاز من HA (HTTP 410) يسجل نفسه من جديد.

### الحركة والشاشة
- الكاميرا الأمامية بدقة واطية ~4 fps (Camera2، بدون معاينة، ما تنحفظ صور)، مقارنة شبكة 32×24 بين الفريمات، تحتاج فريمين متتاليين حتى تعتبرها حركة.
- حركة → تشتغل الشاشة + `motion = on`.
- **وضع الساعة** (`ClockView` + `ClockIcons`، الافتراضي): تصميم "بطاقات" اختاره تقي: ساعة Outfit 200 + تاريخ ar-IQ + تحية يمين، 3 بطاقات يسار (طقس، غرفة، إضاءة وسويجات) بأيقونات Canvas بتدرجات. خلفية midnight (اختيار تقي)، والباقي forest/plum/ember، و christmas (سلسلة أضواء، شجرة، هدايا، ثلج ثابت؛ `clock_snow` يشغّل ثلج متساقط وأضواء ترمش ~8fps، مطفي افتراضياً)، و auto (كرسمس 20/12–6/1). سطوع 12/255، drift ضد الطبع. البيانات من `ha/automations/tablet_clock_cards.yaml` (`command_clock_cards`، تنحفظ بـ Prefs). attribute `clock` بسنسر Screen On.
- **الإطفاء الليلي:** `night_start`/`night_end` لكل تابلت (غرفة النوم: 22:00–07:00). بالليل الخمول = `lockNow` والحركة/التلويحة ما تشغّل.
- **تلويحة اليد** (`LightMonitor`، مفعّل افتراضياً): بس والشاشة مطفية. baseline يتبع الضوء ببطء؛ هبوط لأقل من 40٪ منه ثم رجوع لـ 70٪ خلال 1.2s = تلويحة (cooldown 3s). هبوط يبقى أكثر من 1.2s = ضوء انطفى → baseline جديد. ما يشتغل تحت 3 lx. الحساس on-change فالكلفة تقريباً صفر.
- بدون حركة/لمس لمدة N ثانية (افتراضي 120) → **إطفاء حقيقي** بـ `DevicePolicyManager.lockNow()` (Device Admin)، أو تعتيم لحد السواد إذا Device Admin مو مفعّل.

### أوامر من HA (`notify.mobile_app_<device>`)
| message | data | الوظيفة |
|---|---|---|
| `command_screen_on` | — | تشغيل الشاشة |
| `command_screen_off` | — | إطفاء الشاشة |
| `command_brightness` | `level: 0-255` أو `-1` | السطوع |
| `command_url` | `url: /lovelace/cameras` | فتح صفحة |
| `command_reload` | — | reload |
| `command_zoom` | `level: 130` | زوم % (فوري) |
| `command_font` | `level: 115` | حجم الخط % (فوري) |
| `command_assist` | — | يبدأ سؤال صوتي لـ Assist |
| `command_clock_text` | `text` | سطر تحت الساعة (فارغ يمسحه) |
| `command_clock` | `mode: clock/off` | شنو يصير وقت الخمول |
| `command_clock_cards` | `cards: [{title,value,unit,extra,sub,icon}]` | بطاقات الساعة |
| `command_clock_theme` | `theme`, `snow` | midnight/forest/plum/ember/christmas/auto |
| `command_setting` | أي مفتاح إعداد | يغيّر إعدادات التطبيق فوراً |
| `command_night` | `start`, `end` (HH:mm) | الإطفاء الليلي (start فارغ يلغيه) |
| `command_reboot` | — | إعادة تشغيل (روت) |
| `command_health_reset` | — | تصفير عدادات سنسر App Health |
| `command_update` | `url` اختياري (افتراضي `/local/ha-wall.apk`) | ينزّل APK وينصبه بـ `pm install -r` عبر stdin (روت) |
| أي نص ثاني | `title` اختياري | يشغّل الشاشة ويطلع تنبيه |

القناة: websocket على `/api/websocket` بـ `mobile_app/push_notification_channel` (التسجيل فيه `push_websocket_channel: true`).

### الزوم والخط
- **Zoom %**: يعيد كتابة `<meta name=viewport>` (عرض = عرض الشاشة ÷ الزوم، و`initial-scale` = الزوم) → الصفحة تنرسم أضيق وتتكبّر بدون scroll أفقي. فوري، ويتعاد حسابه وي تدوير الشاشة.
- **Font size %**: `WebSettings.textZoom` → فوري.
- ملاحظة: الزوم "يقفز" عند حد معين لأن HA يغيّر **عدد الأعمدة** حسب العرض. الحل بتصميم الداشبورد (القسم 8) واستخدام Font للتدرج الناعم.

### المساعد الصوتي (Assist)
- زر مايك يسار تحت → `AudioRecord` 16kHz mono → websocket `assist_pipeline/run` (stt→tts)، الصوت binary frames تبدأ بـ `stt_binary_handler_id`، وفريم فيه بس الـ id ينهي الصوت. VAD من HA. الرد يشتغل بـ `MediaPlayer` من `tts_output.url`.
- `conversation_id` ينحفظ حتى الأسئلة المتتالية تتذكر السياق. الحد الأقصى للجلسة 30 ثانية.
- ماكو أي شي يشتغل بين الجلسات، إلا إذا **Wake word** مفعّل.
- **Wake word (مطفي افتراضياً):** الـ run يبدأ من `wake_word` stage (`input.timeout` 3600s و`timeout` الكلي 3720s)، والمايك يبعث بشكل مستمر، وكلمة التنبيه يكشفها HA (add-on openWakeWord + Streaming wake word بالـ pipeline). الرام بالتابلت تقريباً صفر، والشبكة ~32KB/s. بعد كل أمر أو timeout يرجع يبدأ run جديد (backoff لحد 60s إذا HA طافي). الـ foreground service ياخذ type `microphone`.
- رفضنا تشغيل موديل على التابلت (TFLite + openWakeWord) لأنه ياخذ ~20–30MB رام ومكتبات native، والرام هو الأولوية.

### Wi-Fi keep-alive
- Fire OS (MediaTek) كان يتجاهل `WifiLock HIGH_PERF` ويدخل الواي فاي بوضع نوم → ping من 100 لـ 900ms وpacket loss. على LineageOS لازم نعيد الفحص: إذا الـ ping زين وهي Off، خليها Off.
- الحل: بايت UDP واحد لـ gateway (port 9) كل **150ms** (~0.5KB/s). يبدأ فوراً وي كشف الحركة حتى الراديو يصحى قبل اللمس.
- الأوضاع: Off / **While screen is on** (افتراضي) / Always.

---

## 5) بنية الكود

```
app/src/main/java/com/taqi/hawall/
├── App.kt             إعداد WebView debugging، applyZoomAndFont()
├── KioskActivity.kt   WebView، retry، renderer-crash recovery، زوم/خط، hot-corner، dim، brightness، navigate
├── SettingsActivity.kt شاشة الإعدادات (native، بدون AndroidX)
├── Prefs.kt           كل الإعدادات (SharedPreferences)
├── SensorService.kt   Foreground service: سنسرات، heartbeat، أوامر، idle screen-off، keep-alive
├── HaClient.kt        mobile_app: تسجيل، register/update sensors، webhook، 410 → re-register
├── DeviceSensors.kt   قراءة البطارية/الواي فاي وبناء السنسرات
├── CommandChannel.kt  websocket push channel (OkHttp) + reconnect
├── MotionDetector.kt  Camera2 motion detection
├── ScreenController.kt AdminReceiver + wake/off + AppState
├── WifiKeepAlive.kt   UDP keep-alive
├── LightMonitor.kt    حساس الإضاءة (throttled)
├── Assist.kt          مايك → HA Assist pipeline (push-to-talk + wake word عن طريق HA)
├── ImageCache.kt      كاش صور الداشبورد على القرص
├── Root.kt            su helper (اختياري)
├── Updater.kt         OTA من HA (روت)
└── BootReceiver.kt    boot + MY_PACKAGE_REPLACED
res/xml/device_admin.xml  سياسة force-lock فقط
ha/automations/*.yaml     أتمتة الشحن للتابلتات الثلاث
```

---

## 6) البناء والتوقيع (GitHub Actions)

- كل push على `main` يبني APK تلقائياً → **Actions ← آخر run ← Artifacts ← ha-wall-apk** (`ha-wall-<run>.apk`).
- أدوات البناء: **AGP 9.1.1 / Gradle 9.3.1 / compileSdk 37 / Kotlin 2.4.20 (built-in Kotlin) / JDK 17**، runner `ubuntu-24.04` (فيه Android SDK جاهز).
- `minSdk = 26` (`onRenderProcessGone` يحتاج أندرويد 8).
- `targetSdk = 33` (مقصود): 35/36 يجيب حد 6 ساعات يومياً لـ dataSync foreground service ومنع تشغيله من الـ boot (أندرويد 15)، وفرض edge-to-edge، وتجاهل قفل الاتجاه على التابلتات (أندرويد 16). ولا وحدة تفيد kiosk منصّب يدوياً.
- ماكو كود native → APK واحد لكل المعماريات، والحجم بضع ميغابايت (كان ~91MB وي Gecko).
- الـ workflow يبني كمان على كل PR، حتى تجرب الـ APK قبل الدمج.
- **التوقيع:** `keystore/hawall-release.jks` بالمستودع، والباسورد بـ secret اسمه `KEYSTORE_PASSWORD`. **لا تضيّع الباسورد**؛ بدونه التحديثات ما تنصب فوك النسخة القديمة.
- `versionCode` = رقم الـ run.

### سجل النسخ المهمة
| run | التغيير |
|---|---|
| 1–7 | المشروع الأساسي + إصلاحات CI والأدوات |
| 8 | مفتاح توقيع ثابت |
| 10 | كاميرا/إطفاء شاشة/أوامر HA |
| 15 | arm64-v8a |
| 16 | Zoom |
| 17 | Wi-Fi keep-alive |
| 18 | Font size |
| **WebView** | تحويل من GeckoView لـ System WebView (LineageOS 24)، الزوم صار فوري |

---

## 7) تجهيز تابلت (من الصفر)

### التابلت
1. LineageOS 24 بدون GApps، والاتصال بشبكة **HA-Panels** (5GHz).
2. Developer options: **Settings ← About tablet ← Build number** 7 مرات ← فعّل **USB debugging**.
3. **Screen lock: None** (بدون PIN/باسورد).

### الحاسبة (Windows)
- adb: `winget install Google.PlatformTools` ثم افتح CMD جديد. كل أمر **بسطر لحاله** (CMD ينفذ أول سطر بس إذا لصقت مجموعة).

```
adb devices
cd %USERPROFILE%\Downloads\Compressed
tar -xf ha-wall-apk.zip
adb install -r ha-wall-<رقم>.apk
adb shell cmd package set-home-activity com.taqi.hawall/.KioskActivity
adb shell appops set com.taqi.hawall SYSTEM_ALERT_WINDOW allow
adb shell dumpsys deviceidle whitelist +com.taqi.hawall
adb shell pm grant com.taqi.hawall android.permission.CAMERA
adb shell dpm set-active-admin com.taqi.hawall/.AdminReceiver
adb shell settings put global ntp_server <عنوان المايكروتك>
adb shell settings put global captive_portal_mode 0
adb shell am start -n com.taqi.hawall/.KioskActivity
```
- التحديث لاحقاً: بس `adb install -r` بالنسخة الجديدة؛ الإعدادات والصلاحيات تبقى.
- أول تحديث من نسخة Gecko (≤18) للـ WebView: لازم تسجيل دخول HA مرة وحدة، لأن بيانات تسجيل الدخول مال Gecko ما تنتقل.
- إزالة التطبيق: أطفئ Device Admin أول: `adb shell dpm remove-active-admin com.taqi.hawall/.AdminReceiver`.

### إعدادات التطبيق
| الخانة | القيمة |
|---|---|
| URL | العنوان **المحلي** `http://10.0.9.x:8123` (مو Cloudflare) |
| Dashboard path | مثل `/dashboard-wall/0?kiosk` |
| Token | Long-lived token (Profile ← Security). للصق: اضغط الخانة ثم `adb shell input text "TOKEN"` |
| Device name | Kitchen / Bedroom / Hall … (يحدد أسماء السنسرات) |
| Zoom % | 100 (أو قبل حد القفزة) |
| Font size % | حسب الذوق (110–120) |
| Wi-Fi keep-alive | While screen is on |
| Screen off after | 120 ثانية |

ثم **Test sensors** (لازم OK) ← **Save & open** ← تسجيل دخول HA مرة وحدة.

---

## 8) Home Assistant

### أتمتة الشحن 20–80٪
الملفات: `ha/automations/{kitchen,bedroom,hall}_tablet_charging.yaml`

| التابلت | السنسر | الريلي |
|---|---|---|
| المطبخ | `sensor.kitchen_battery_level` | `switch.kitchen_tablet_relay` |
| غرفة النوم | `sensor.bedroom_battery_level` | `switch.bedroom_tablet_relay` |
| الصالة | `sensor.hall_battery_level` | `switch.hall_tablet_relay` |

المنطق (reconcile بدل الاعتماد على لحظة العبور):
- ينطلق عند: عبور 20/80، رجوع الريلي من unavailable، بدء HA، توقف بيانات التابلت 15 دقيقة، وكل 10 دقايق.
- ≤20 أو التابلت ما يبعث (`stale`) → شحن. ≥80 → إطفاء. بينهم → ما يغيّر.
- `stale` يعتمد `last_reported` لأن سنسرات Mobile App **ما تصير unavailable** لما الجهاز يطفى.
- **خطأ انحل:** تخزين `states.sensor.x` بمتغير يحوّله لنص → النسبة تطلع -1 والإطفاء ما يصير. الحل: `states('sensor.x') | float(-1)` مباشرة.
- تم التحقق بالـ trace والسجل: الريلي انطفى تلقائياً 8:10:05 من الفحص الدوري.

### الداشبورد
- `kiosk_mode: hide_header: true` (Kiosk Mode من HACS)، أو `?kiosk` بالرابط، `?disable_km` للخروج.
- Sections view: أضف
  ```yaml
  max_columns: 3
  dense_section_placement: true
  ```
  حتى 3 sections يملون العرض (الافتراضي 4 أعمدة → عمود فارغ، وسبب قفزة الزوم).

### Watchdog
- `KioskActivity.watchdog` كل 30s: `evaluateJavascript` يرجع `hass.connected`. سيء لمدة 120s → `loadUrl` (ورا الساعة، ما يأثر عليها). ما رجع رد خلال 20s → `rebuildWebView`. `/auth/` مستثنى. العدادات بسنسر Dashboard (`watchdog_reloads`, `ha_connected`).
- الـ WebView ما ينوقف أبداً (ولا `onPause`) حتى يبقى فوري.

### التحكم من HA
- `command_setting` بـ `SensorService.applySettings`، يتطبق فوراً (keep-alive، heartbeat، الكاميرا، wake word، السطوع، الزوم، الساعة). سنسر `app_settings` يعرض القيم.
- `ha/scripts/hawall_setting.yaml` (واجهة)، `ha/automations/tablet_offline_alert.yaml` (last_reported > 900s → تلفون تقي + persistent notification).
- **أسماء الـ notify:** المطبخ `mobile_app_wall_tablet`، الصالة `_2`، غرفة النوم `_3` (كل الأجهزة اسمها "Wall Tablet"، وبـ HA name_by_user: تابلت المطبخ/الصالة/الغرفة). جهاز قديم "Hall Tablet" (sw 28) بعده موجود.

### كاش الصور
- `ImageCache.kt` بـ `shouldInterceptRequest`: صور `/local/`, `/hacsfiles/`, `/api/image/serve/` من كاش على القرص (80MB، LRU)، stale-while-revalidate مرة بكل تشغيل. السبب: HA على http فالـ service worker ما يشتغل.

### السطوع التلقائي
- blueprint `ha/blueprints/automation/hawall/auto_brightness.yaml` + أتمتة لكل تابلت `ha/automations/*_tablet_brightness.yaml`.
- المعادلة: `min + (max-min) × log10(lux+1)/log10(max_lux+1)` → 0lx=15، 5lx=87، 50lx=172، 400lx+=255 (تم فحصها بـ template بـ HA).

### حد الشحن من النظام
- LineageOS عنده **Settings ← Battery ← Charging control** (وضع Limit مثلاً 80٪)، بس يطلع **فقط إذا الجهاز بيه دعم HAL** (`vendor.lineage.health`). ما لكيت تأكيد أن build مال trona يدعمه، فلازم تشوفه بالتابلت نفسه.
- إذا موجود: فعّله مرة وحدة بكل تابلت (Limit 80٪)، وهو أدق من الريلي ويشتغل حتى إذا HA طافي. خلي أتمتة الريلي احتياط.
- إذا مو موجود: التطبيق ما يكدر يضيفه. الخيار الوحيد بالروت هو module مثل ACC (يكتب على sysfs مال الشاحن)، ونتيجته على MT8183 مو مضمونة. فالريلي يبقى الحل الأساسي.

### MCP
- اتصال Claude بـ HA يشوف بس الكيانات المسموح بيها لـ Assist (**Settings ← Voice assistants ← Expose**).

---

## 9) الشبكة

### MikroTik — حجب الإنترنت عن التابلتات
**الدرس الأهم:** `drop` كان يخلي أي طلب خارجي بالصفحة يعلك لحد الـ timeout → ثقل. `reject` يرفض فوراً → صار سلس.
```
/ip firewall address-list add list=no-internet address=10.0.9.19-10.0.9.22 comment="wall tablets"
/ip firewall filter add chain=forward src-address-list=no-internet out-interface=PPPoE protocol=tcp action=reject reject-with=tcp-reset comment="tablets no internet (tcp)"
/ip firewall filter add chain=forward src-address-list=no-internet out-interface=PPPoE action=reject reject-with=icmp-admin-prohibited comment="tablets no internet (other)"
/system ntp server set enabled=yes
```
- تابلت جديد بعنوان خارج المدى → أضفه للـ address-list، واعمل static lease.
- فحص التأخير الحقيقي من الراوتر: `/ping 10.0.9.20 count=20` (الهدف 5–25ms).

### Grandstream GWN7670
**SSID التابلتات (HA-Panels)** — 5GHz فقط، WPA2 (AES)، Client Isolation off (أندرويد 16 يدعم WPA3، فممكن WPA2/WPA3 mixed إذا حبيت):
| خيار | قيمة |
|---|---|
| DTIM Period | 1 |
| Convert IP multicast to unicast | Active mode |
| Multicast/Broadcast Suppression | Disabled |
| ARP Proxy | Enabled |
| U-APSD | **Disabled** |
| Target Wakeup Time | Disabled |
| 11R / 11K / 11V | Disabled |
| Device Membership | لازم يكون الـ AP مضاف وإلا الشبكة ما تطلع |

**SSID الـ IoT** — 2.4GHz فقط، WPA2-PSK، DTIM 1 (أو 3 إذا جرس على بطارية)، suppression/unicast/ARP proxy off، 11R/K/V off، TWT off، U-APSD on فقط لأجهزة البطارية.
**راديو 2.4:** عرض 20MHz، قناة ثابتة 1/6/11 (مو Auto).
**راديو 5:** قناة مو DFS (36–48 أو 149–161)، 80MHz.
**Airtime Fairness:** on على 5GHz، off على 2.4 بعد فصل التلفونات عنه. التلفونات بـ MLO → إن أمكن خلي MLO على 5+6GHz فقط.
**الكلاود:** بعد النقل لـ GDMS، الإعدادات المحلية ما تنتقل؛ ترقية الـ firmware من System/Devices، وإذا ما متوفرة → Return وتحديث محلي.

---

## 10) المشاكل والدروس

| المشكلة | السبب | الحل |
|---|---|---|
| تصفح ثقيل وفصل | WebView قديم بـ Fire OS | GeckoView مدمج، وبعدها LineageOS 24 + System WebView |
| ثقل وتأخير الأيقونات | `drop` على WAN | `reject` |
| تأخير أول لمسة / ping عالي | نوم الواي فاي (MediaTek) | keep-alive + DTIM 1 + U-APSD off |
| الإطفاء ما يصير بالأتمتة | متغير state object صار نص | `states()` مباشرة |
| مراقبة التابلت الطافي | Mobile App sensors ما تصير unavailable | `last_reported > 900s` |
| قفزة الزوم | HA يغيّر عدد الأعمدة | `max_columns: 3` + Font % |
| حجم APK | Gecko لعدة معماريات وغير مضغوط | انحل نهائياً بشيل Gecko |
| Build failures | GeckoView الجديد يطلب AGP 9.1 وKotlin 2.4 | ترقية الأدوات |
| روم معدّل | bootloader مقفل تشفيرياً | انفتح لاحقاً → LineageOS 24 |

---

## 11) شغلات مفتوحة / أفكار قادمة

- [ ] تنصيب نسخة WebView على التابلتات الثلاث وتسجيل دخول HA مرة وحدة.
- [ ] فحص ping كل تابلت على LineageOS مع keep-alive Off وOn (الهدف ≤25ms).
- [ ] تطبيق `max_columns: 3` بالداشبورد، وضبط Font % بدل الزوم.
- [ ] التأكد أن الكاميرا تكشف حركة والشاشة مطفية كلياً (attribute `camera`)؛ إذا لا → وضع التعتيم.
- [ ] فصل VLAN لشبكة الـ IoT (مقترح).
- [ ] ترقية GWN7670 لـ 1.0.27.18 عند توفرها.
- [ ] فحص **Charging control** بإعدادات LineageOS بكل تابلت.
- [ ] نسخ blueprint السطوع والأتمتات لـ HA.
- [ ] تابلت غرفة النوم: Night from 22:00 to 07:00 بالإعدادات.
- [ ] إضافة أتمتة `tablet_clock_cards.yaml` لـ HA؛ اختياري: label `clock_switch` على السويجات المهمة. (sensor.hall/kitchen/bedroom_temperature كانت unavailable وقت الفحص.) (نوافذ `alert/confirm` صارت تشتغل وي WebView.)
