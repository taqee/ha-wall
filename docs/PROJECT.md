# HA Wall — ملخص المشروع الكامل

> آخر تحديث: 14 كانون الأول 2026 · آخر نسخة مبنية: **18** (`ha-wall-18.apk`)
> المستودع: `github.com/taqee/ha-wall` (private)

هذا الملف يجمع كل الشغل اللي صار على المشروع: ليش بدأ، شنو يسوي التطبيق، شلون ينبني وينصب، إعدادات Home Assistant والشبكة، والمشاكل اللي انحلت ودروسها. أي شخص (أو أي محادثة جديدة) يكدر يكمل الشغل من هنا.

---

## 1) المشكلة الأصلية

- تابلتات **Amazon Fire HD 10 (2021)** معلّقة على الحائط كلوحات تحكم Home Assistant.
- تطبيق HA الرسمي وFully Kiosk يعتمدون على **Android System WebView** مال Fire OS، وأمازون ما تحدّثه، ولا يمكن تبديله بـ WebView مال غوغل.
- النتيجة: تصفح ثقيل، فصل وانقطاع، وتأخير بالاستجابة.
- المطلوب: لانشر خاص يعتمد محرك متصفح حديث مستقل، ويبعث **سنسرات البطارية** لـ HA حتى نتحكم بالشحن (التابلت على الحائط مربوط شاحن بريلي).

## 2) الحل باختصار

تطبيق Android اسمه **HA Wall** (`com.taqi.hawall`):
- يعرض الداشبورد بمحرك **GeckoView** (فايرفوكس) مضمّن داخل التطبيق، فما يتأثر بقِدم WebView النظام.
- يسجّل نفسه بـ HA كجهاز **Mobile App** (نفس آلية التطبيق الرسمي) ويبعث سنسرات.
- كشف حركة بالكاميرا الأمامية + إطفاء شاشة حقيقي.
- يستقبل أوامر من HA عن طريق `notify.mobile_app_*`.
- يمنع نوم الواي فاي (Wi-Fi keep-alive).

---

## 3) الأجهزة والبيئة

| الشي | التفاصيل |
|---|---|
| التابلت | Fire HD 10 (2021) — `trona`، MediaTek MT8183، Fire OS 7 (Android 9) |
| المعمارية | `arm64-v8a,armeabi-v7a,armeabi` → نبني **arm64-v8a** |
| Bootloader | **ما ينفتح** (مقفل تشفيرياً من أمازون) → ماكو روم معدّل. root مؤقت فقط وخطر، ما ننصح بيه |
| التابلتات | المطبخ، غرفة النوم، الصالة — عناوين `10.0.9.19–10.0.9.22` |
| الراوتر | MikroTik CHR (`[admin@CHR Router]`)، WAN عبر PPPoE |
| الـ AP | Grandstream **GWN7670** (Wi-Fi 7)، مُدار من GDMS Networking (gdms.cloud) |
| الشحن | ريلي لكل تابلت (ESPHome) — `restore_mode` يرجع **On** بعد رجوع الكهرباء |

---

## 4) مميزات التطبيق

### العرض (Kiosk)
- شاشة كاملة، زر Back ما يطلع من التطبيق (يرجع داخل HA بس).
- إعادة محاولة تلقائية عند فشل التحميل (5 ثواني تتضاعف لحد دقيقة)، وإعادة تحميل فور رجوع الشبكة.
- إذا مات content process مال Gecko (نقص رام) يعيد بناء الجلسة.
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
| `command_channel` | sensor | connected / disconnected |

- تتحدث فوراً وي أي تغيير بالشحن/النسبة/الحركة، + heartbeat كل 5 دقايق، + بعد رجوع الشبكة.
- التوكن يُستخدم بس للتسجيل الأول؛ بعدها كلشي عبر webhook الجهاز. إذا انمسح الجهاز من HA (HTTP 410) يسجل نفسه من جديد.

### الحركة والشاشة
- الكاميرا الأمامية بدقة واطية ~4 fps (Camera2، بدون معاينة، ما تنحفظ صور)، مقارنة شبكة 32×24 بين الفريمات، تحتاج فريمين متتاليين حتى تعتبرها حركة.
- حركة → تشتغل الشاشة + `motion = on`.
- بدون حركة/لمس لمدة N ثانية (افتراضي 120) → **إطفاء حقيقي** بـ `DevicePolicyManager.lockNow()` (Device Admin)، أو تعتيم لحد السواد إذا Device Admin مو مفعّل.

### أوامر من HA (`notify.mobile_app_<device>`)
| message | data | الوظيفة |
|---|---|---|
| `command_screen_on` | — | تشغيل الشاشة |
| `command_screen_off` | — | إطفاء الشاشة |
| `command_brightness` | `level: 0-255` أو `-1` | السطوع |
| `command_url` | `url: /lovelace/cameras` | فتح صفحة |
| `command_reload` | — | reload |
| `command_zoom` | `level: 130` | زوم % (يعيد تشغيل التطبيق) |
| `command_font` | `level: 115` | حجم الخط % (فوري) |
| أي نص ثاني | `title` اختياري | يشغّل الشاشة ويطلع تنبيه |

القناة: websocket على `/api/websocket` بـ `mobile_app/push_notification_channel` (التسجيل فيه `push_websocket_channel: true`).

### الزوم والخط
- **Zoom %**: يغيّر كثافة الشاشة اللي يشوفها Gecko (`displayDensityOverride`) → يحتاج إعادة تشغيل التطبيق (تلقائية).
- **Font size %**: `fontSizeFactor` → يتطبق فوراً.
- ملاحظة: الزوم "يقفز" عند حد معين لأن HA يغيّر **عدد الأعمدة** حسب العرض. الحل بتصميم الداشبورد (القسم 8) واستخدام Font للتدرج الناعم.

### Wi-Fi keep-alive
- Fire OS (MediaTek) يتجاهل `WifiLock HIGH_PERF` ويدخل الواي فاي بوضع نوم → ping من 100 لـ 900ms وpacket loss.
- الحل: بايت UDP واحد لـ gateway (port 9) كل **150ms** (~0.5KB/s). يبدأ فوراً وي كشف الحركة حتى الراديو يصحى قبل اللمس.
- الأوضاع: Off / **While screen is on** (افتراضي) / Always.

---

## 5) بنية الكود

```
app/src/main/java/com/taqi/hawall/
├── App.kt             GeckoRuntime واحد (زوم/خط)، restartApp(), applyFontSize()
├── KioskActivity.kt   العرض، retry، crash recovery، hot-corner، dim، brightness، navigate
├── SettingsActivity.kt شاشة الإعدادات (native، بدون AndroidX)
├── Prefs.kt           كل الإعدادات (SharedPreferences)
├── SensorService.kt   Foreground service: سنسرات، heartbeat، أوامر، idle screen-off، keep-alive
├── HaClient.kt        mobile_app: تسجيل، register/update sensors، webhook، 410 → re-register
├── DeviceSensors.kt   قراءة البطارية/الواي فاي وبناء السنسرات
├── CommandChannel.kt  websocket push channel (OkHttp) + reconnect
├── MotionDetector.kt  Camera2 motion detection
├── ScreenController.kt AdminReceiver + wake/off + AppState
├── WifiKeepAlive.kt   UDP keep-alive
└── BootReceiver.kt    boot + MY_PACKAGE_REPLACED
res/xml/device_admin.xml  سياسة force-lock فقط
ha/automations/*.yaml     أتمتة الشحن للتابلتات الثلاث
```

---

## 6) البناء والتوقيع (GitHub Actions)

- كل push على `main` يبني APK تلقائياً → **Actions ← آخر run ← Artifacts ← ha-wall-apk** (`ha-wall-<run>.apk`).
- أدوات البناء: **AGP 9.1.1 / Gradle 9.3.1 / compileSdk 37 / Kotlin 2.4.20 (built-in Kotlin) / JDK 17**، runner `ubuntu-24.04` (فيه Android SDK جاهز).
- GeckoView: `geckoviewVersion=+` (آخر نسخة، كانت 158). `minSdk` يتعدل تلقائياً: ≥144 → 26، و`143.+` → 21 للأجهزة القديمة.
- `targetSdk = 33` (مقصود، يتجنب قيود foreground service بأندرويد 14).
- APK واحد **arm64-v8a**، والـ `.so` مضغوطة (`useLegacyPackaging`) → الحجم ~91MB (أغلبه محرك Gecko).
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
| **18** | Font size |

---

## 7) تجهيز تابلت (من الصفر)

### التابلت
1. إعداد Fire OS، والاتصال بشبكة **HA-Panels** (5GHz).
2. Developer options: **Settings ← Device Options ← About Fire Tablet** ← اضغط **Serial Number** 7 مرات ← فعّل **USB debugging**.
3. **بدون PIN/باسورد** لشاشة القفل.

### الحاسبة (Windows)
- adb: `winget install Google.PlatformTools` ثم افتح CMD جديد. كل أمر **بسطر لحاله** (CMD ينفذ أول سطر بس إذا لصقت مجموعة).

```
adb devices
cd %USERPROFILE%\Downloads\Compressed
tar -xf ha-wall-apk.zip
adb install -r ha-wall-18.apk
adb shell appops set com.taqi.hawall SYSTEM_ALERT_WINDOW allow
adb shell dumpsys deviceidle whitelist +com.taqi.hawall
adb shell pm grant com.taqi.hawall android.permission.CAMERA
adb shell dpm set-active-admin com.taqi.hawall/.AdminReceiver
adb shell settings put global ntp_server <عنوان المايكروتك>
adb shell settings put global captive_portal_mode 0
adb shell am start -n com.taqi.hawall/.KioskActivity
```
- التحديث لاحقاً: بس `adb install -r` بالنسخة الجديدة؛ الإعدادات والصلاحيات تبقى.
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

### تعطيل تطبيقات أمازون (اختياري، قابل للترجيع)
```
adb shell pm list packages | findstr amazon
adb shell pm disable-user --user 0 <package>
adb shell pm enable <package>
```
آمنة: `com.amazon.kindle`, `com.amazon.avod.thirdpartyclient`, `com.amazon.mp3`, `com.amazon.cloud9`, `com.amazon.photos`, `com.amazon.mShop.android`, `com.audible.application.kindle`, `com.goodreads.kindle`, `com.amazon.dee.app`, `com.amazon.weather`, `com.amazon.zico`, `com.amazon.kindle.kso`, `com.amazon.venezia`.
اختيارية: `com.amazon.firelauncher` (بعد التأكد أن HA Wall يفتح وي الـ boot)، `com.amazon.device.software.ota`.
**لا تقرب:** `com.android.*`, `com.amazon.dcp`, `com.amazon.device.settings`, `com.amazon.device.sync`, `com.amazon.device.messaging`.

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
**SSID التابلتات (HA-Panels)** — 5GHz فقط، WPA2 (AES) فقط (Android 9 ما يدعم WPA3)، Client Isolation off:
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
| تصفح ثقيل وفصل | WebView قديم | GeckoView مدمج |
| ثقل وتأخير الأيقونات | `drop` على WAN | `reject` |
| تأخير أول لمسة / ping عالي | نوم الواي فاي (MediaTek) | keep-alive + DTIM 1 + U-APSD off |
| الإطفاء ما يصير بالأتمتة | متغير state object صار نص | `states()` مباشرة |
| مراقبة التابلت الطافي | Mobile App sensors ما تصير unavailable | `last_reported > 900s` |
| قفزة الزوم | HA يغيّر عدد الأعمدة | `max_columns: 3` + Font % |
| حجم APK | Gecko لعدة معماريات وغير مضغوط | معمارية وحدة + compressed libs |
| Build failures | GeckoView الجديد يطلب AGP 9.1 وKotlin 2.4 | ترقية الأدوات |
| روم معدّل | bootloader مقفل تشفيرياً | غير ممكن |

---

## 11) شغلات مفتوحة / أفكار قادمة

- [ ] تنصيب النسخة 18 على التابلتات الثلاث (غرفة النوم والصالة كانوا على Fully Kiosk).
- [ ] التأكد من ping كل تابلت بعد keep-alive (الهدف ≤25ms).
- [ ] تطبيق `max_columns: 3` بالداشبورد، وضبط Font % بدل الزوم.
- [ ] التأكد أن الكاميرا تكشف حركة والشاشة مطفية كلياً (attribute `camera`)؛ إذا لا → وضع التعتيم.
- [ ] فصل VLAN لشبكة الـ IoT (مقترح).
- [ ] ترقية GWN7670 لـ 1.0.27.18 عند توفرها.
- أفكار: PromptDelegate لنوافذ `alert/confirm`، سنسر رام/حرارة معالج، OTA تحديث التطبيق من HA.
