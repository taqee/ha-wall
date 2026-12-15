# HA Wall — لانشر Home Assistant للتابلت الحائطي (LineageOS)

> 📘 الملخص الكامل للمشروع (الشبكة، الأتمتة، الدروس، خطوات التجهيز): [docs/PROJECT.md](docs/PROJECT.md) — وأتمتة الشحن بـ [ha/automations](ha/automations)، أو كلها كـ integration بـ [custom_components/hawall](custom_components/hawall) (القسم 11)

تطبيق أندرويد خفيف يفتح داشبورد Home Assistant بـ **System WebView** مال النظام (LineageOS يجي وي WebView مبني على Chromium ويتحدث وي كل تحديث للروم). **ما يحتاج خدمات غوغل** (GMS / Play Services) نهائياً. ويسجّل التابلت بـ HA كجهاز **Mobile App** ويبعث سنسرات البطارية.

> النسخ القديمة كانت تضمّن محرك GeckoView لأن WebView مال Fire OS كان قديم وما يتبدل. هسه التابلتات على LineageOS 24 (أندرويد 16)، فرجعنا لـ WebView النظام: الحجم نزل من ~91MB لأقل من 5MB.

## شنو يسوي
- Kiosk بشاشة كاملة، وزر Back ما يطلعك من التطبيق.
- إذا فشل التحميل يعيد المحاولة تلقائياً (5 ثواني تتضاعف لحد دقيقة)، وأول ما يرجع النت يعيد التحميل فوراً.
- إذا مات الـ renderer process مال WebView (crash أو نقص رام)، يبني الـ WebView من جديد ويرجع يحمّل الداشبورد (`onRenderProcessGone`).
- Reload كامل كل N ساعة (الافتراضي 12) حتى ينظف الذاكرة.
- يشتغل وي تشغيل التابلت، ومسجّل كـ Home launcher.
- Foreground service يمسك Wi-Fi lock حتى ما ينطفي الواي فاي، ويبعث السنسرات:
  - فوراً إذا تغيّر الشحن أو الشاحن أو نسبة البطارية
  - وكل 5 دقايق heartbeat
  - وبعد ما يرجع النت

### السنسرات اللي تطلع بـ HA
| Entity | النوع |
|---|---|
| Battery Level | `%`، device_class battery |
| Battery State | charging / discharging / full / not_charging |
| Is Charging | binary_sensor، device_class battery_charging |
| Charger Type | ac / usb / wireless / none |
| Battery Temperature | °C |
| Battery Health | good / overheat / … |
| WiFi Signal Strength | dBm (مفيد تشخّص منه الفصل) |
| Motion | binary_sensor motion، من كاميرا التابلت الأمامية (attribute `camera` يبين حالة الكاميرا) |
| Screen On | binary_sensor، هل الشاشة شغالة |
| Command Channel | connected / disconnected، حالة استقبال الأوامر من HA. attribute `webview` يبين نسخة WebView المستخدمة |
| Dashboard | loaded / loading / error. attributes: `url` الصفحة الحالية، `renderer_crashes` عدد مرات crash الـ WebView |
| Light Level | lx من حساس الإضاءة (إذا موجود). يتحدث فوراً إذا الإضاءة تغيّرت أكثر من 30٪، وبحد أقصى مرة كل 30 ثانية |
| Memory Free | الرام الفاضي بالـ MB. attributes: `total_mb`، `low_memory` |
| Thermal Status | none / light / moderate / severe / critical… (حالة الحرارة والـ throttling). attribute `headroom` |
| App Health | عدد مرات التعليق. attributes: `main_hangs` (واجهة التطبيق علكت أكثر من 5 ثواني، و`last_hang_where` وين علكت)، `renderer_hangs` (صفحة الداشبورد ما ترد؛ إذا بقت 20 ثانية تنقتل وتنبني من جديد، `renderer_killed`)، `memory_pressure`، `last_exit` + `last_exit_detail` (ليش التطبيق طفى آخر مرة: anr / low_memory / crash… وياه الـ trace)، `last_crash`. تصفّر بـ `command_health_reset` |
| Last Boot | timestamp آخر تشغيل للجهاز |
| App Started | timestamp آخر تشغيل للتطبيق (يكشف الـ crash أو التحديث) |

---

## 1) البناء (بدون Android Studio)
1. ارفع المجلد لريبو GitHub (private عادي).
2. GitHub Actions يبني الـ APK تلقائياً. تلقاه بـ **Actions ← آخر run ← Artifacts ← ha-wall-apk**.
3. **التوقيع:** مفتاح التوقيع موجود بـ `keystore/hawall-release.jks` (الريبو private). ضيف باسورده كـ secret باسم `KEYSTORE_PASSWORD` من **Settings ← Secrets and variables ← Actions**. بدونه، كل build ينوقّع بمفتاح debug مؤقت، والتحديث ما ينثبت فوك النسخة القديمة.

> أو افتحه بـ Android Studio وسوّي Build ← Generate APK.

### المتطلبات
- أندرويد 8 أو أعلى (`minSdk 26`). مصمم لـ LineageOS 24 (أندرويد 16) على Fire HD 10 (2021).
- `targetSdk 33` مقصود: الاستهداف 35/36 يجيب قيود ما تفيد الـ kiosk (حد 6 ساعات يومياً لـ foreground service نوع dataSync بأندرويد 15، ومنع تشغيله من الـ boot، وغيرها). أندرويد 16 ينصّبه عادي.
- APK واحد يشتغل على كل المعماريات، لأن ماكو كود native.

---

## 2) التثبيت على التابلت
فعّل **Settings ← About tablet ← Build number** (7 ضغطات) ← **Developer options ← USB debugging**، وبعدين:

```bash
adb install -r ha-wall.apk

# يخلي التطبيق يقدر يفتح نفسه بعد الـ boot (أندرويد 10+)
adb shell appops set com.taqi.hawall SYSTEM_ALERT_WINDOW allow

# يطلّعه من Doze حتى ما ينقتل ولا يوقف الواي فاي
adb shell dumpsys deviceidle whitelist +com.taqi.hawall

# إطفاء الشاشة الحقيقي (Device Admin). أو فعّله من زر بشاشة الإعدادات
adb shell dpm set-active-admin com.taqi.hawall/.AdminReceiver

# صلاحية الكاميرا لكشف الحركة. أو وافق عليها لما تطلع بأول تشغيل
adb shell pm grant com.taqi.hawall android.permission.CAMERA
```
> ⚠️ ما تكدر تمسح التطبيق وهو Device Admin. لازم تطفيه أول من **Settings ← Security & privacy ← More security settings ← Device admin apps**، أو بالأمر:
> `adb shell dpm remove-active-admin com.taqi.hawall/.AdminReceiver`

**مهم:** لا تخلي PIN أو باسورد على شاشة القفل (**Screen lock: None**). التطبيق يطلع فوك شاشة القفل ويتجاوزها، بس الـ PIN يمنع هذا.

> **التحديث من نسخة GeckoView (18 أو أقدم):** نفس مفتاح التوقيع، فـ `adb install -r` ينصب فوكها والإعدادات تبقى. بس الـ WebView ما يشارك بيانات Gecko، فلازم **تسجّل دخول HA مرة وحدة** بعد التحديث. الجهاز بـ HA (webhook والسنسرات) يبقى نفسه.

### التشغيل التلقائي وي الـ boot
التطبيق يفتح وحده بعد تشغيل التابلت وبعد كل تحديث. بأندرويد 10 وفوك، النظام يمنع أي تطبيق يفتح شاشة من الخلفية، فلازم وحدة من هذني (الأولى أضمن):
1. **خليه الـ Home app** (الخطوة الجاية). النظام بنفسه يفتحه أول ما يقلع، فما يعتمد على أي إذن.
2. أو `adb shell appops set com.taqi.hawall SYSTEM_ALERT_WINDOW allow`، حتى الـ BootReceiver يكدر يفتحه.

خدمة السنسرات تبدأ من الـ boot. الكاميرا والمايك يشتغلون أول ما الداشبورد ينفتح، لأن أندرويد يسمح بيهن بس لما التطبيق ظاهر. **بدون شاشة قفل** الـ boot يكمل للداشبورد مباشرة.

### خلّيه الـ Home launcher (مستحسن)
على LineageOS تختاره من **Settings ← Apps ← Default apps ← Home app ← HA Wall**، أو بالأمر:
```bash
adb shell cmd package set-home-activity com.taqi.hawall/.KioskActivity
```
هيج يرجع للداشبورد بزر Home وبعد الـ boot بدون أي إذن إضافي. بشاشة الإعدادات أكو زر يبين إذا هو الـ Home app أو لا. للرجوع اختار **Trebuchet** من نفس المكان.

### WebView
- LineageOS يجي وي WebView خاص بيه (`com.android.webview`، مبني من Chromium) ويتحدث وي تحديثات الروم الشهرية. فحدّث الروم بانتظام حتى يبقى الـ WebView حديث.
- تشوف النسخة من **Developer options ← WebView implementation**، أو من attribute `webview` بسنسر Command Channel بـ HA.
- ماكو أي اعتماد على Google Play Services. الروت **مو مطلوب** لأي ميزة بالتطبيق.

### Wi-Fi keep-alive
مشكلة نوم الواي فاي كانت من Fire OS (MediaTek). على LineageOS ممكن ما تحتاجها: جرّب **Off** بالإعدادات وافحص الـ ping من الراوتر، وإذا رجع التأخير رجّعها **While screen is on**.

---

## 3) الإعداد
1. بـ HA روح **Profile ← Security ← Long-lived access tokens** وسوّي توكن.
2. أول تشغيل تطلعلك شاشة الإعدادات:
   - **URL:** استخدم العنوان المحلي `http://192.168.x.x:8123`، أسرع وما يمر بالـ Cloudflare Tunnel.
   - **Dashboard path:** مثلاً `/dashboard-wall/0`.
   - **Token:** التوكن اللي سويته.
   - **Device name:** مثلاً `Wall Tablet`.
3. دوس **Test sensors**، لازم يطلع الجهاز بـ **Settings ← Devices ← Mobile App**.
4. **Save & open** وسجّل دخول HA مرة وحدة بالصفحة. الجلسة تنحفظ.

**ترجع للإعدادات:** دوس 5 مرات خلال 3 ثواني على الزاوية **اليمين التحتانية** للشاشة.

> التوكن يُستخدم بس بالتسجيل الأول. بعدها كل التحديثات تروح عن طريق webhook الجهاز، مثل تطبيق HA الرسمي بالضبط.
> إذا مسحت الجهاز من HA، التطبيق يحس (HTTP 410) ويسجّل نفسه من جديد بالتحديث الجاي.

---

## 4) الحركة والشاشة
- الكاميرا الأمامية تشتغل بدقة واطية حوالي 4 فريمات بالثانية، ومحد يشوفها ولا تنحفظ أي صورة. التطبيق يقارن الفريمات حتى يكشف الحركة.
- **تلويحة اليد:** إذا الشاشة مطفية ومرّرت إيدك فوك حساس الإضاءة (فوك الشاشة)، تشتغل فوراً. يتحسب بس إذا الضوء نزل لأقل من 40٪ ورجع خلال ~1.2 ثانية، فإطفاء ضوء الغرفة أو الغيوم ما يشغّلها. ما يشتغل بالظلام الكامل (أقل من 3 lx). تطفيه من الإعدادات: **Wake screen with a hand wave**.
- إذا صارت حركة: تشتغل الشاشة، و`binary_sensor.wall_tablet_motion` يصير `on`، ويرجع `off` بعد 30 ثانية بدون حركة.
- **وضع الساعة** (الافتراضي): إذا مرت المدة بدون حركة ولا لمس، تطلع شاشة الساعة بسطوع واطي (12 من 255): الوقت والتاريخ بالعربي وتحية حسب الوقت يمين، ويسار 3 بطاقات (الطقس، حرارة ورطوبة الغرفة، المصابيح والسويجات الشغالة) بأيقونات ملوّنة. الخلفية تختارها من الإعدادات (midnight الافتراضي، forest، plum، ember، christmas، أو auto اللي يصير كرسمس من 20 كانون الأول لـ 6 كانون الثاني وبعدها midnight).
- **وضع الكرسمس** (`christmas`): خلفية خضرة غامقة، سلسلة أضواء ملوّنة فوق، قبعة بابا نوئيل على أول رقم بالساعة، شجرة بزينة ونجمة وهدايا يمين تحت، وثلج ثابت. كله مرسوم بالكود بدون صور. الثلج المتساقط والأضواء اللي ترمش اختيارية (`clock_snow`، مطفية افتراضياً) لأنها ترسم ~8 مرات بالثانية وقت ما الساعة ظاهرة فقط. لمسة أو حركة أو تلويحة ترجع الداشبورد.
  - كلها مرسومة بالكود مرة بالدقيقة، بدون صور ولا أنيميشن (~1–2MB، أغلبها خطّين Outfit وIBM Plex Sans Arabic مرخصة OFL). وتتحرك كم بكسل كل دقيقة حتى ما تطبع على الشاشة.
  - بيانات البطاقات تجي من الأتمتة `ha/automations/tablet_clock_cards.yaml` (كل دقيقتين). للسويجات: حط label اسمه `clock_switch` على السويجات اللي تريد تنعد، وإلا يعد كل السويجات ما عدا الريلي وسويجات الإعدادات.
  - تطفيها من الإعدادات: **When idle show a clock**.
- **الإطفاء الليلي لكل تابلت:** بإعدادات التابلت حط **Night from** مثلاً `22:00` و**ends at** `07:00` (مثلاً بس بتابلت غرفة النوم). بهالوقت، إذا ما مستخدم، الشاشة تنطفي كلياً بدل الساعة، والحركة والتلويحة ما يشغّلوها. اللمس وأوامر HA تشتغل عادي.
- إذا مرت المدة المحددة بدون حركة ولا لمس (الافتراضي 120 ثانية)، تنطفي الشاشة **إطفاء حقيقي** بـ `lockNow`. إذا Device Admin مو مفعّل، تتعتّم لحد السواد بدال الإطفاء.
- الإعدادات (الحساسية، المدة، تشغيل الكاميرا وإطفائها) تلقاها بشاشة الإعدادات. وبيها زر **"Test: screen off now"** تجرب بيه.

> **إذا الكاميرا ما تكشف حركة والشاشة مطفية:** بعض الأجهزة توقف الكاميرا مع إطفاء الشاشة. تابع الـ attribute `camera` مال سنسر Motion: إذا يطلع `error` أو `disconnected` بعد الإطفاء، شيل علامة "Real screen-off" من الإعدادات وخليها تتعتّم. التعتيم يخلي الكاميرا شغالة دائماً.
> وبالظلام الكامل الكاميرا ما تشوف شي، فالإضاءة الخافتة لازمة.

### أوامر من Home Assistant
التطبيق يستقبل أوامر من `notify.mobile_app_wall_tablet` (الاسم يتبع اسم الجهاز):

```yaml
# شغّل الشاشة (مثلاً من جرس الباب أو حساس الباب)
service: notify.mobile_app_wall_tablet
data:
  message: command_screen_on

# اطفي الشاشة
service: notify.mobile_app_wall_tablet
data:
  message: command_screen_off

# السطوع 0-255، أو -1 حتى يرجع لإعداد النظام
service: notify.mobile_app_wall_tablet
data:
  message: command_brightness
  data:
    level: 40

# افتح صفحة معينة (مثلاً الكاميرات وقت يدك الجرس)
service: notify.mobile_app_wall_tablet
data:
  message: command_url
  data:
    url: /lovelace/cameras

# الزوم بالنسبة المئوية (100 = عادي). يتطبق فوراً بدون restart
service: notify.mobile_app_wall_tablet
data:
  message: command_zoom
  data:
    level: 130

# حجم الخط بالنسبة المئوية (100 = عادي). يتطبق فوراً بدون restart
service: notify.mobile_app_wall_tablet
data:
  message: command_font
  data:
    level: 120

# سطر تحت الساعة (مثلاً من أتمتة الطقس). نص فارغ يمسحه
service: notify.mobile_app_wall_tablet
data:
  message: command_clock_text
  data:
    text: "غائم ١٨° · الصالة ٢٢°"

# شنو يصير وقت ما محد يستخدمه: clock أو off
service: notify.mobile_app_wall_tablet
data:
  message: command_clock
  data:
    mode: clock

# بطاقات الساعة (الأتمتة الجاهزة تبعثها). icon: weather:<حالة HA> أو home, bulb, toggle, humidity, lock, unlock, bolt
service: notify.mobile_app_wall_tablet
data:
  message: command_clock_cards
  data:
    cards:
      - { title: الطقس, value: "18", unit: "°", sub: غائم جزئياً, icon: "weather:partlycloudy" }
      - { title: داخل البيت, value: "22", unit: "°", extra: "48%", sub: الصالة, icon: home }
      - { title: الإضاءة والسويجات, value: "٥ شغّالة", sub: "٣ مصابيح · ٢ سويج", icon: bulb }

# لون خلفية الساعة: midnight / forest / plum / ember / christmas / auto  (snow: true اختياري للكرسمس)
service: notify.mobile_app_wall_tablet
data:
  message: command_clock_theme
  data:
    theme: midnight

# وقت الإطفاء الليلي (start فارغ يلغيه)
service: notify.mobile_app_wall_tablet_3
data:
  message: command_night
  data:
    start: "22:00"
    end: "07:00"

# اعمل reload للصفحة
service: notify.mobile_app_wall_tablet
data:
  message: command_reload

# ابدأ سؤال صوتي لـ Assist (كأنك ضغطت زر المايك)
service: notify.mobile_app_wall_tablet
data:
  message: command_assist

# إعادة تشغيل التابلت (يحتاج روت)
service: notify.mobile_app_wall_tablet
data:
  message: command_reboot

# تحديث التطبيق من HA (يحتاج روت). حط الـ APK بـ /config/www/ha-wall.apk
# الرابط اختياري، الافتراضي /local/ha-wall.apk
service: notify.mobile_app_wall_tablet
data:
  message: command_update
  data:
    url: /local/ha-wall.apk

# أي رسالة ثانية تشغّل الشاشة وتطلع كتنبيه على الشاشة
service: notify.mobile_app_wall_tablet
data:
  title: الباب
  message: أكو أحد بالباب
```
> إذا ما طلع `notify.mobile_app_wall_tablet` بعد التحديث، دوس **Re-register device in HA** بالإعدادات.

مثال: الإضاءة تشتغل من حركة التابلت:
```yaml
alias: Hall light from tablet motion
trigger:
  - platform: state
    entity_id: binary_sensor.wall_tablet_motion
    to: "on"
condition:
  - condition: sun
    after: sunset
action:
  - service: light.turn_on
    target: { entity_id: light.hall }
```

---

## 5) المساعد الصوتي (Assist)
- زر مايك صغير بالزاوية **اليسار التحتانية** (تكدر تطفيه من الإعدادات). اضغطه واحچي، والتطبيق يبعث الصوت مباشرة لـ **Assist pipeline** مال HA، ويشغّل الرد الصوتي. ضغطة ثانية تلغي.
- ما يعتمد على غوغل ولا على متصفح: التطبيق يسجّل الصوت (16kHz) ويبعثه بالـ websocket مال HA. HA هو اللي يحس متى خلصت كلام (VAD).
- يحتاج pipeline بيه STT وTTS (مثلاً Whisper وPiper محلي، أو Home Assistant Cloud). إذا تريد pipeline غير الافتراضي، حط الـ id مالته بالإعدادات.
- ما ياكل رام بين الأسئلة: الاتصال والمايك يشتغلون بس وقت الضغط.
- أول مرة يطلب صلاحية المايك، أو: `adb shell pm grant com.taqi.hawall android.permission.RECORD_AUDIO`

### كلمة التنبيه (اختياري، مطفية افتراضياً)
التابلت **ما يشغّل أي موديل**: يبعث صوت المايك لـ HA، وHA هو اللي يسمع كلمة التنبيه. هيج ما ياخذ رام بالتابلت (بس buffer صغير للمايك)، وكلفته ~32KB/s على الشبكة المحلية لكل تابلت.
1. نصّب add-on **openWakeWord** بـ HA (Settings ← Apps).
2. بـ **Settings ← Voice assistants** افتح الـ pipeline، وبالقائمة (⋮) فعّل **Streaming wake word**، واختار الكلمة (مثلاً `ok nabu` أو `hey jarvis`).
3. بإعدادات التطبيق فعّل **Wake word**. إذا الـ pipeline مو الافتراضي، حط الـ id مالته.

لما HA يسمع الكلمة، الشاشة تشتغل وتطلع "Listening…"، وتكمل سؤالك عادي. وتشتغل حتى والشاشة مطفية.
> كلمة مخصصة مثل "hi HA" تحتاج موديل مدرّب لـ openWakeWord. تسويه من notebook مالهم بـ Google Colab (صوت صناعي، بدون تسجيل)، وتحط ملف الـ `.tflite` بـ `/share/openwakeword` بـ HA. التطبيق ما يحتاج أي تغيير.

## 6) الروت (اختياري)
`command_reboot` و`command_update` يحتاجن `su` (Magisk أو KernelSU). أول مرة ينفذ أمر، لازم توافق على طلب الروت بالتابلت. بدون روت يطلع تنبيه وما يصير شي، وباقي التطبيق يشتغل عادي.
- **التحديث من HA:** انسخ الـ APK الجديد لـ `/config/www/ha-wall.apk` وابعث `command_update`. التطبيق ينزله وينصبه بـ `pm install -r` ويرجع يفتح وحده. أندرويد يرفض أي APK مو موقّع بنفس المفتاح.

## 7) كاش الصور
الصور اللي بالداشبورد (الخلفية، وأي صورة من `/local/` أو `/hacsfiles/` أو صور HA المرفوعة) تنحفظ على **الذاكرة الداخلية مو الرام**، وتطلع فوراً وي كل تشغيل. التطبيق يتأكد مرة وحدة بكل تشغيل إذا الصورة تغيّرت (ETag)، فإذا بدّلت الخلفية تطلع الجديدة بالتحميل الجاي. الحد 80MB والأقدم ينمسح. باقي ملفات HA تتكاشّ بكاش الـ WebView العادي.

## 8) السطوع التلقائي من HA
blueprint بـ `ha/blueprints/automation/hawall/auto_brightness.yaml` (انسخه لـ `/config/blueprints/automation/hawall/`)، والأتمتات الجاهزة للتابلتات الثلاث بـ `ha/automations/*_tablet_brightness.yaml`. يحوّل الـ lux لسطوع بمنحنى لوغاريتمي (الحد الأدنى 15 بالظلام، 255 من 400lx وفوك)، ويبعثه بـ `command_brightness`.

## 9) Watchdog والتحكم من HA
- **Watchdog:** كل 30 ثانية التطبيق يسأل الصفحة إذا واجهة HA متصلة (`hass.connected`). إذا بقت عالكة أو مقطوعة دقيقتين، يسوي reload. وإذا الصفحة ما ترد أبداً (renderer معلّك)، يبني الـ WebView من جديد. هذا يصير ورا شاشة الساعة، فالساعة ما تنقطع ولا ترمش. صفحة تسجيل الدخول مستثناة. سنسر Dashboard بيه `ha_connected` و`watchdog_reloads`.
- **الـ WebView يبقى محمّل دائماً**، حتى والساعة ظاهرة أو الشاشة مطفية، حتى يفتح فوراً.
- **تنبيه إذا تابلت طفى:** `ha/automations/tablet_offline_alert.yaml` يبعث تنبيه لتلفونك وpersistent notification إذا تابلت ما بعث بيانات 15 دقيقة، ويبلغك من يرجع.
- **تغيير الإعدادات من HA:** `command_setting` يغيّر أي إعداد بدون ما تلمس التابلت، ويتطبق فوراً. والقيم الحالية تطلع كـ attributes بسنسر **App Settings**. وأكو script بواجهة (`ha/scripts/hawall_setting.yaml`) تختار منه التابلت والإعداد والقيمة.
```yaml
service: notify.mobile_app_wall_tablet_2
data:
  message: command_setting
  data:
    screen_off_seconds: 300
    clock_theme: plum
    keepalive_mode: "off"      # off / screen_on / always
```
المفاتيح: `brightness`, `screen_off_seconds`, `idle_clock`, `clock_theme`, `clock_snow`, `clock_brightness`, `night_start`, `night_end`, `keepalive_mode`, `motion_enabled`, `motion_sensitivity`, `wake_on_motion`, `wave_wake`, `full_screen_off`, `wake_word`, `reload_hours`, `heartbeat_minutes`, `zoom`, `font`, `keep_screen_on`.

### أسماء التابلتات بـ HA (مهم)
التابلتات الثلاث مسجّلة باسم الجهاز "Wall Tablet"، وخدمات `notify.mobile_app_*` تنبني على هذا الاسم، فالثلاثة يشتركون بخدمة وحدة: `notify.mobile_app_wall_tablet`، وهي توصل لتابلت **واحد بس**. `_2` و`_3` ما موجودات. الحل الأسهل هو الـ integration (القسم 11): تبعث لكل تابلت بالـ webhook مالته فما يهمها الاسم.

## 10) أتمتة حماية البطارية (مقترحة)
التابلت المعلّق ومربوط شحن 24 ساعة، البطارية مالته تنفخ. ركّب له سوكت ذكي وخلي HA يشحنه بين 20 و80٪:

```yaml
alias: Wall tablet battery 20-80
mode: single
trigger:
  - platform: numeric_state
    entity_id: sensor.wall_tablet_battery_level
    below: 20
    id: "low"
  - platform: numeric_state
    entity_id: sensor.wall_tablet_battery_level
    above: 80
    id: "high"
action:
  - choose:
      - conditions: [{ condition: trigger, id: "low" }]
        sequence: [{ service: switch.turn_on, target: { entity_id: switch.tablet_plug } }]
      - conditions: [{ condition: trigger, id: "high" }]
        sequence: [{ service: switch.turn_off, target: { entity_id: switch.tablet_plug } }]
```
غيّر أسماء الـ entities حسب اسم الجهاز والسوكت عندك. وتكدر تضيف تنبيه إذا `binary_sensor.wall_tablet_is_charging` صار off وانت ما طافيه، لأن هذا معناه الشاحن انفصل.

## 11) Integration لـ Home Assistant (بدل الـ YAML)
بـ `custom_components/hawall` أكو integration تسوي كل شغل الـ YAML اللي بـ `ha/`، وتضيف أزرار وإعدادات لكل تابلت على صفحة الجهاز مالته.

**التثبيت (نسخ يدوي، الريبو خاص فـ HACS ما يكدر يقراه):**
1. انسخ مجلد `custom_components/hawall` كامل لـ `/config/custom_components/hawall` (بـ Samba أو File editor أو Studio Code Server).
2. Restart لـ Home Assistant.
3. Settings ← Devices & services ← Add integration ← **HA Wall**.
4. اختار جهاز التابلت (Mobile App)، واكتب اسم الغرفة (المطبخ / الصالة / غرفة النوم).
5. الصفحة الثانية: ريلي الشاحن، الطقس، سنسرات حرارة ورطوبة الغرفة، والميزات اللي تريدها. كررها للتابلتات الثلاث.
6. **بعدين طفّي الأتمتات القديمة** (charging, brightness, clock cards, offline alert) حتى ما يصير شغل مكرر.

**التحديث:** انسخ المجلد من جديد فوك القديم، وrestart.

**شنو تعطيك لكل تابلت:**
- أزرار: تشغيل/إطفاء الشاشة، reload، Assist، reboot، تحديث التطبيق.
- أرقام: السطوع، سطوع الساعة، وقت الخمول، الزوم، حجم الخط، حساسية الحركة، reload كل N ساعة، heartbeat.
- اختيارات: لون الساعة، Wi-Fi keep-alive.
- سويجات: ساعة وقت الخمول، إطفاء بالليل (ووقت البداية والنهاية)، إطفاء حقيقي، تلويحة اليد، كشف الحركة، كلمة التنبيه، وسويجات الميزات نفسها.
- نص "فتح صفحة": اكتب `/lovelace/cameras` ويفتحها.
- خدمة `hawall.command` لأي أمر من أتمتة: `device_id` + `command` + `data`.

**تحديث التطبيق من HA (OTA):** كل تابلت عنده كيان update اسمه "App"، يطلع بـ Settings ← Updates إذا أكو نسخة أجدد، ودوسة Install تكفي. HA ينزّل الـ APK لـ `/config/www/ha-wall-<build>.apk`، والتابلت يسحبه ويثبته ويرجع يفتح. إذا فشل، السبب يطلع بنافذة التحديث.
- **بدون روت:** لازم مرة وحدة تسمح لـ HA Wall يثبت تطبيقات: Settings ← Apps ← HA Wall ← Install unknown apps ← Allow (التطبيق يفتحلك هالصفحة إذا ما مسموح). أول تحديث يطلب منك دوسة **Update** على التابلت، والتحديثات اللي بعده تصير وحدها (أندرويد 12+).
- **ويا روت:** يتثبت بصمت.
- إذا دست Install وما طلع شي على التابلت: نافذة Update تطلع من شاشة الكيوسك، فإذا الشاشة طافية تطلع أول ما تشتغل (من build 50).
- **من GitHub:** كل build على main ينزل كـ Release (`build-<N>`). سوّي fine-grained token: GitHub ← Settings ← Developer settings ← Fine-grained tokens ← Generate. Repository access: Only select repositories ← `ha-wall`. Permissions: **Contents: Read-only** بس. حطه بـ Configure مال أي تابلت (واحد يكفي للكل).
- **بدون token:** حط الـ APK بـ `/config/www/` باسم `ha-wall-<build>.apk` (نفس اسمه من CI)، وHA يعرضه كتحديث.

**الميزات (تتغير من Configure أو من سويجاتها):**
- **شحن 20-80:** يشغّل الريلي تحت الحد الأدنى ويطفيه فوك الأعلى. إذا التابلت ما بعث 15 دقيقة يشغّل الشحن. يتأكد كل 10 دقايق ومن يرجع الريلي بعد انقطاع الكهرباء.
- **سطوع تلقائي** (مطفي افتراضياً): نفس منحنى الـ blueprint.
- **بطاقات الساعة:** الطقس، حرارة ورطوبة الغرفة، عدد المصابيح والسويجات الشغالة. تنبعث إذا تغيّرت، وكل 10 دقايق على الأقل. السويجات: اللي تختارها، أو اللي عليها label `clock_switch`، وإلا الكل ما عدا الريلي وسويجات الإعدادات.
- **تنبيه الانطفاء:** persistent notification (وتلفونك إذا حطيت خدمته) إذا ما بعث بيانات N دقيقة، ويمسحه من يرجع.
- **جرس الباب** (مطفي افتراضياً، لكل تابلت): لما سنسر الجرس (مثلاً `binary_sensor.door_visitor` من ريولنك) يصير on، التابلت يشتغل ويفتح الكاميرا كنافذة فوك نفس الداشبورد (`?more-info-entity-id=camera...`)، أو صفحة تحددها انت. بعد المدة (افتراضياً 90 ثانية) يرجع للصفحة اللي چان عليها، إلا إذا انت لمست وطلعت منها. البث يشتغل بس والنافذة مفتوحة، فما ياكل رام بعدين. اختار الكاميرا الـ fluent (substream) لأنها أخف.

---

## ملاحظات
- النوافذ مثل `alert()` و`confirm()` و`prompt()` تطلع عادي (WebChromeClient).
- **الزوم** يعيد كتابة `<meta name=viewport>` مال الصفحة حتى ينرسم الداشبورد على عرض أضيق ويتكبّر، مثل زوم المتصفح، بدون scroll أفقي. **حجم الخط** هو `textZoom` مال WebView. الاثنين يتطبقون فوراً.
- الحجم أقل من 5MB، لأن ماكو محرك متصفح مضمّن.
- التطبيق ماخذ wake lock جزئي حتى يضمن الـ heartbeat والشاشة مطفية. هذا يصرف شوية بطارية زيادة بفترات عدم الشحن.
- الكاميرا المشتغلة بشكل مستمر تصرف طاقة وتسخّن الجهاز شوية. لهذا خلي الشحن على أتمتة 20–80٪ اللي فوك.
