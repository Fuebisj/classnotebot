# ClassNoteBot

اپلیکیشن اندرویدی برای **ورود خودکار به کلاس آنلاین دانشگاه و ضبط خودکار صدای جلسه**، بدون نیاز به حضور کاربر.

برنامه روی BlueStacks (Android 11) اجرا می‌شود، طبق برنامهٔ هفتگی سر ساعت با آلارم دقیق بیدار می‌شود، در سامانه لاگین می‌کند، کلاس را باز می‌کند، صدای داخلیِ جلسه را با `AudioPlaybackCapture` ضبط می‌کند و فایل نهایی را در آرشیو دستگاه منتشر می‌کند.

| مورد | مقدار |
| --- | --- |
| نسخهٔ فعلی | **2.4-stable** (`versionCode 15`) |
| Application ID | `ir.classnotebot` |
| minSdk / targetSdk / compileSdk | 29 / 33 / 34 |
| زبان و ابزار | Java 17، Gradle 8.7، AGP — **بدون هیچ dependency خارجی** |
| رابط کاربری | یک Activity + WebView + پل JavaScript |
| خروجی بیلد | GitHub Actions → artifact با نام `ClassNoteBot-APK` |
| محیط هدف | BlueStacks 5 / App Player، **Android 11 (API 30)**، ABI x86_64 |

---

## چرا این پروژه وجود دارد

کلاس‌ها در ساعت‌های پراکنده و پشت سر هم برگزار می‌شوند. هدف این است که هیچ جلسه‌ای از دست نرود:

1. آلارم دقیق ۲ دقیقه قبل از شروع کلاس شلیک می‌شود.
2. برنامه اگر بسته باشد بالا می‌آید، اگر باز باشد Intent را مستقیم تحویل می‌گیرد.
3. لاگین و ورود به کلاس به‌صورت خودکار در WebView انجام می‌شود.
4. ضبط صدای داخلی شروع می‌شود و تا پایان بازهٔ کلاس ادامه دارد.
5. فایل `.m4a` بسته و در `Music/ClassNoteBot` منتشر می‌شود.

---

## الزامات قطعی (نه اختیاری)

- **Android 10 (API 29) یا بالاتر.** `AudioPlaybackCaptureConfiguration` قبل از API 29 وجود ندارد. روی نمونه‌های Nougat/Pie بلواستک ضبط صدای داخلی **هرگز** کار نمی‌کند و برنامه این را صریحاً روی صفحه اعلام می‌کند (`Diagnostics.java`).
- **یک WebView provider سالم روی سیستم.** بدون آن صفحهٔ سامانه لود نمی‌شود. راهنمای کامل عیب‌یابی: [`docs/TROUBLESHOOTING.md`](docs/TROUBLESHOOTING.md).
- **اجازهٔ ضبط (MediaProjection) فقط یک‌بار در هر session.** از نسخهٔ 2.4 تأیید دوم عمداً نادیده گرفته می‌شود؛ دلیلش را در [`docs/RECORDING-SAFETY.md`](docs/RECORDING-SAFETY.md) بخوانید.
- **اجازهٔ Exact Alarm و اجرای در پس‌زمینه** باید فعال بماند، وگرنه آلارم کلاس شلیک نمی‌شود.

---

## شروع سریع

```bash
# ۱) بیلد در GitHub Actions به‌صورت خودکار با هر push انجام می‌شود
#    artifact: ClassNoteBot-APK  →  ClassNoteBot.apk

# ۲) نصب روی نمونهٔ بلواستک
"C:\Program Files\BlueStacks_nxt\HD-Adb.exe" devices
"C:\Program Files\BlueStacks_nxt\HD-Adb.exe" install -r -d "C:\path\to\ClassNoteBot.apk"

# ۳) اجرا
"C:\Program Files\BlueStacks_nxt\HD-Adb.exe" shell am start -n ir.classnotebot/.MainActivity
```

بیلد محلی: `gradle assembleDebug` (JDK 17 لازم است).

---

## نقشهٔ مخزن

```
.github/workflows/build-apk.yml     بیلد خودکار APK دیباگ روی هر push
app/build.gradle                    نسخه، SDK، Java 17
app/src/main/AndroidManifest.xml    مجوزها، سرویس mediaProjection، رسیورها
app/src/main/assets/config.json     برنامهٔ هفتگی + پارامترهای ضبط (پیش‌فرض)
app/src/main/java/ir/classnotebot/  کل منطق برنامه (۱۹ کلاس)
app/src/main/res/layout/            activity_main.xml (میزبان WebView: @+id/webHost)
docs/                               مستندات پروژه
```

### مستندات

| فایل | محتوا |
| --- | --- |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | معماری، نقش هر کلاس، جریان کامل یک جلسه |
| [`docs/RECORDING-SAFETY.md`](docs/RECORDING-SAFETY.md) | ریشهٔ کرش دقیقهٔ ۲۰ و هفت محافظ نسخهٔ 2.4 |
| [`docs/CONFIG.md`](docs/CONFIG.md) | همهٔ کلیدهای `config.json` و برنامهٔ هفتگی |
| [`docs/CHANGELOG.md`](docs/CHANGELOG.md) | تاریخ تکامل نسخه‌ها از 1.9 تا 2.4 |
| [`docs/TROUBLESHOOTING.md`](docs/TROUBLESHOOTING.md) | WebView بلواستک، آلارم، ضبط، لاگ‌ها |
| [`docs/BUILD-AND-DEPLOY.md`](docs/BUILD-AND-DEPLOY.md) | بیلد، نصب، تست پذیرش |

---

## مجوزهای اندروید

`INTERNET` · `ACCESS_NETWORK_STATE` · `RECORD_AUDIO` · `FOREGROUND_SERVICE` · `FOREGROUND_SERVICE_MEDIA_PROJECTION` · `POST_NOTIFICATIONS` · `WAKE_LOCK` · `SCHEDULE_EXACT_ALARM` · `RECEIVE_BOOT_COMPLETED`

---

## فایل‌های تشخیصی روی دستگاه

| مسیر | کاربرد |
| --- | --- |
| `Android/data/ir.classnotebot/files/classnotebot-log.txt` | لاگ کامل برنامه (env، ui، scheduler، capture، recovery) |
| `Android/data/ir.classnotebot/files/crash-last.txt` | استک آخرین کرش کشنده (`App.java`) |
| `Android/data/ir.classnotebot/files/config.json` | تنظیمات خارجی — **بر asset اولویت دارد** |
| `Android/data/ir.classnotebot/files/recording-state.txt` | نشانگر ضبط در جریان، مبنای بازیابی پس از کرش |
| `Android/data/ir.classnotebot/files/Music/ClassNoteBot/` | فایل خام ضبط قبل از انتشار |
| `Music/ClassNoteBot/` | آرشیو نهایی منتشرشده در MediaStore |

> ⚠️ اگر `config.json` خارجی وجود داشته باشد، برنامهٔ هفتگیِ داخل APK **نادیده گرفته می‌شود**. برای اعمال برنامهٔ جدید یا آن فایل را حذف کنید یا از «ویرایش درس‌ها» داخل برنامه استفاده کنید.

---

## شاخه‌ها

| شاخه | وضعیت |
| --- | --- |
| `main` | شاخهٔ اصلی و پایدار — نسخهٔ 2.4-stable |
| `rahyab` | نسخهٔ آزمایشی سامانهٔ رهیاب، شامل `PathEditor` که هنوز به main ادغام نشده |
| `unified-archive-fix` | اصلاحات آرشیو، آمادهٔ بررسی برای PR |
| `؟؟؟؟؟؟؟؟؟؟` | شاخهٔ آزمایشی قدیمی، منسوخ — استفاده نشود |

---

## کارهای باقی‌مانده

- [ ] ادغام `PathEditor` از شاخهٔ `rahyab` در `main`
- [ ] سخت‌گیری overlay آرشیو قبل از شروع ضبط
- [ ] بررسی و بستن PR شاخهٔ `unified-archive-fix`
- [ ] تست میدانی نسخهٔ 2.4 روی نمونهٔ تازهٔ بلواستک (سناریوی تغییر ساعت حین ضبط + تأیید دوبارهٔ پرمیشن)
