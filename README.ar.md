# HA Wall

[English](README.md)

يحوّل تابلت أندرويد للوحة تحكم حائطية لـ Home Assistant. المشروع جزئين بنفس رقم النسخة:

- **التطبيق** (`ha-wall-<build>.apk`): متصفح kiosk خفيف يعرض الداشبورد، يبعث سنسرات التابلت لـ HA ويستقبل أوامر منه. ما يحتاج خدمات غوغل.
- **الإضافة** (`custom_components/hawall`، تتنصب من HACS): إعدادات وأزرار وتحديث التطبيق لكل تابلت، وحماية البطارية والسطوع التلقائي وبطاقات الساعة وتنبيه الانطفاء بدون YAML.

## المتطلبات

- أندرويد 8 أو أحدث وي System WebView محدّث.
- Home Assistant 2025.3 أو أحدث.

## التثبيت

### 1. التطبيق

1. نزّل `ha-wall-<build>.apk` من [Releases](https://github.com/taqee/ha-wall/releases/latest) ونصبه على التابلت.
2. بـ HA روح **Profile ← Security** وسوّي Long-lived access token.
3. بإعدادات التطبيق اكتب رابط HA، مسار الداشبورد (مثلاً `/lovelace/0`)، التوكن، واسم الجهاز. دوس **Test sensors**، وبعدها **Save & open** وسجّل دخول مرة وحدة.

التوكن يبقى على التابلت، ويستخدمه للتسجيل بـ HA ولاتصال الأوامر وAssist. استخدم الرابط المحلي إذا تكدر، بس انتبه: وي `http://` التوكن ما يكون مشفّر على شبكتك.

حتى ترجع للإعدادات دوس **5 مرات على الزاوية اليمين التحتانية** خلال 3 ثواني.

### 2. الإضافة

1. بـ HACS: **⋮ ← Custom repositories**، ضيف `https://github.com/taqee/ha-wall` بنوع **Integration**، ونزّل **HA Wall**.
2. سوّي Restart لـ Home Assistant.
3. **Settings ← Devices & services ← Add integration ← HA Wall**، اختار جهاز التابلت واكتب اسم الغرفة. كررها لكل تابلت.

## تجهيز التابلت

- خلي **Screen lock** على **None**.
- خلي HA Wall هو **Home app** حتى يفتح وي كل تشغيل.
- أوامر الصلاحيات بـ adb موجودة بـ [README الإنكليزي](README.md#recommended-tablet-setup).

## تحديث التطبيق

كل تابلت عنده كيان تحديث اسمه **App**. دوسة Install تنزّل الـ APK على HA والتابلت ينصبه. اسمح لـ HA Wall بـ **Install unknown apps** مرة وحدة. أول تحديث يحتاج دوسة على التابلت، وبعدها يصير وحده من أندرويد 12 وفوك.

الأوامر للأتمتة وباقي التفاصيل بـ [README الإنكليزي](README.md#commands-in-automations).
