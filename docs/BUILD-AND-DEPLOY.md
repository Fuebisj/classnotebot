# بیلد، نصب و تست

## بیلد خودکار (روش اصلی)

ورکفلو: `.github/workflows/build-apk.yml`

```yaml
on:
  push:
    branches: [ "**" ]     # هر push روی هر شاخه‌ای بیلد می‌شود
  workflow_dispatch:        # اجرای دستی هم ممکن است
```

محیط بیلد:

| مورد | مقدار |
| --- | --- |
| Runner | `ubuntu-latest` |
| JDK | Temurin 17 |
| Android SDK | `platform-tools`، `platforms;android-34`، `build-tools;34.0.0` |
| Gradle | 8.7 |
| دستور | `gradle assembleDebug --no-daemon --stacktrace` |
| خروجی | `out/ClassNoteBot.apk` |
| Artifact | `ClassNoteBot-APK` (با `if-no-files-found: error`) |

برای گرفتن APK: تب **Actions** → آخرین اجرای موفق → بخش Artifacts → `ClassNoteBot-APK`.

> فقط بیلد **debug** ساخته می‌شود. هیچ keystore امضای releaseی در مخزن نیست — عمدی است.

---

## بیلد محلی

```bash
# نیاز: JDK 17 و Android SDK 34
gradle assembleDebug
# خروجی: app/build/outputs/apk/debug/app-debug.apk
```

پروژه هیچ dependency خارجی ندارد، پس بیلد سریع است و مشکل رزولوشن وابستگی ندارد.

---

## نصب روی بلواستک

```bat
set ADB="C:\Program Files\BlueStacks_nxt\HD-Adb.exe"

%ADB% devices
%ADB% install -r -d "C:\Users\<you>\Downloads\ClassNoteBot.apk"
%ADB% shell am start -n ir.classnotebot/.MainActivity
```

- `-r` بازنویسی روی نسخهٔ قبلی
- `-d` اجازهٔ downgrade (موقع تست بین نسخه‌ها لازم می‌شود)

اگر چند instance بالا است، سریال را صریح بدهید:

```bat
%ADB% -s emulator-5556 install -r -d "...\ClassNoteBot.apk"
```

---

## مراحل راه‌اندازی اولیه روی یک Instance تازه

1. ساخت instance با Android 11 و تنطیمات مندرج در [`TROUBLESHOOTING.md`](TROUBLESHOOTING.md).
2. بررسی سلامت WebView:
   ```bat
   %ADB% shell dumpsys webviewupdate | findstr /i "Any WebView package installed"
   ```
3. نصب APK و اجرا.
4. دادن مجوزها: میکروفون، نوتیفیکیشن، آلارم دقیق، غیرفعال‌کردن بهینه‌سازی باتری.
5. ورود نام کاربری و رمز سامانه (در `Credentials` ذخیره می‌شود).
6. بررسی برنامهٔ هفتگی در «ویرایش درس‌ها» — باید ۷ جلسه باشد.
7. تأیید پرمیشن ضبط — **فقط یک بار**.
8. یک ضبط کوتاه آزمایشی برای تأیید خروجی در `Music/ClassNoteBot`.

---

## قوانین عملیاتی حین ضبط

این موارد در نسخهٔ 2.4 دیگر باعث کرش نمی‌شوند، اما برای بهترین نتیجه رعایت کنید:

| کار | وضعیت |
| --- | --- |
| زدن دوبارهٔ دکمهٔ پرمیشن | بی‌اثر و ایمن — پیام اطلاع‌رسانی می‌گیرید |
| تغییر ساعت کلاس‌ها | ایمن — بعد از پایان ضبط اعمال می‌شود |
| بستن کل بلواستک | ✖ ضبط قطع می‌شود (فایل با `_ناقص` علامت می‌خورد) |
| نصب نسخهٔ جدید APK حین ضبط | ✖ پروسه کشته می‌شود |
| خالی ماندن فضای دیسک زیر ۳۰۰MB | ضبط امن متوقف می‌شود |

---

## تست پذیرش نسخهٔ 2.4

چک‌لیست کامل در انتهای [`RECORDING-SAFETY.md`](RECORDING-SAFETY.md). خلاصه:

```
[ ] ضبط با یک تأیید شروع شود
[ ] تأیید دوم پرمیشن حین ضبط → بدون وقفه
[ ] تغییر ساعت کلاس حین ضبط → به تعویق بیفتد
[ ] جلسهٔ ۳۰ دقیقه‌ای کامل → عبور از دقیقهٔ ۲۰–۲۱
[ ] دو کلاس پشت سر هم دوشنبه ۸–۱۰ و ۱۰–۱۲ → دو فایل سالم
[ ] kill دستی حین ضبط → بازیابی و علامت `_ناقص`
[ ] لاگ classnotebot-log.txt بدون خطای غیرمنتطره
```
