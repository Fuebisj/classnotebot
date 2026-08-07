# عیب‌یابی

## ابزار پایه

بلواستک `adb` معمولی را در PATH نمی‌گذارد. مسیر درست:

```bat
"C:\Program Files\BlueStacks_nxt\HD-Adb.exe" devices
```

دستورات پرکاربرد:

```bat
set ADB="C:\Program Files\BlueStacks_nxt\HD-Adb.exe"

%ADB% shell getprop ro.product.cpu.abi
%ADB% shell getprop ro.build.version.sdk
%ADB% shell dumpsys webviewupdate
%ADB% shell pm list packages | findstr /i "webview trichrome"
%ADB% shell am force-stop ir.classnotebot
%ADB% shell am start -n ir.classnotebot/.MainActivity
%ADB% install -r -d "C:\path\to\ClassNoteBot.apk"
%ADB% logcat -d | findstr /i classnotebot
%ADB% pull /sdcard/Android/data/ir.classnotebot/files/classnotebot-log.txt
%ADB% pull /sdcard/Android/data/ir.classnotebot/files/crash-last.txt
```

---

## مورد ۱: برنامه بالا می‌آید ولی صفحهٔ سامانه لود نمی‌شود (نبود WebView)

### نشانه‌ها

در لاگ برنامه:

```
[env] webview = unknown
[ui] WebView create failed
[ui] onCreate ok web=false
```

در logcat:

```
android.webkit.WebViewFactory$MissingWebViewPackageException:
    Failed to load WebView provider: No WebView installed
```

در `dumpsys webviewupdate`:

```
Any WebView package installed: false
Current WebView package is null
Preferred WebView package: none
Invalid package com.android.chrome ... reason: No WebView-library manifest flag
com.android.webview is NOT installed.
```

### ریشه

برخی image‌های بلواستک فقط پکیج با نام `com.android.webview` را به‌عنوان provider معتبر می‌پذیرند. هر چیز دیگری — حتی `com.google.android.webview` نصب‌شده از Play Store — پذیرفته نمی‌شود.

### چیزهایی که امتحان شدند و جواب ندادند

| تلاش | نتیجه |
| --- | --- |
| WebView 141.0.7390.43 (minAPI29 x86/x86_64) | نصب شد، provider نشد |
| WebView 131.0.6778.260 (minAPI26–maxAPI28) | نصب شد، provider نشد |
| WebView 131.0.6778.260 (minAPI29 arm64/armv7) | ناسازگار با ABI |
| WebView 131.0.6778.260 (minAPI29 x86/x86_64) | نصب شد، provider نشد |
| WebView 146.0.7680.164 (minAPI29 x86/x86_64) | نصب شد، provider نشد |
| نصب از Play Store (150.0.7871.181 + beta + canary) | نصب شد، `dumpsys` همچنان `false` |
| Trichrome Library APK | `Invalid APK file` |
| `cmd webviewupdate set-webview-implementation` | `Unknown command` |
| `pm enable com.android.webview` | `Unknown package` |
| ریستارت سیستم + Force Stop + پاک‌کردن کش | بی‌تأثیر |
| لینک prebuilt مخزن LineageOS | فایل Git-LFS pointer می‌دهد (۱۳۴ بایت، نه APK واقعی) |

### راه‌حل قطعی ✅

**یک Instance تازه بسازید.** روی image خراب، این مشکل عملاً غیرقابل‌رفع است.

تنطیمات تأییدشده برای Fresh Instance:

| تنطیم | مقدار |
| --- | --- |
| Android | 11 (Pie/Nougat کار نمی‌کند — نیاز به API 29+) |
| CPU | High — 4 Cores |
| RAM | Enhanced — 4 GB |
| Resolution | Landscape 1600×900 |
| DPI | 240 |
| ABI | Custom — هر چهار گزینه تیک باشد |
| Performance mode | High Performance |

بعد از ساخت، تأیید بگیرید:

```bat
%ADB% shell dumpsys webviewupdate | findstr /i "Any WebView package installed"
:: انتظار: Any WebView package installed: true
```

---

## مورد ۲: برنامه حین ضبط کرش می‌کند

روی نسخهٔ 2.4 و بالاتر این مورد باید رفع شده باشد. اگر باز رخ داد:

1. `crash-last.txt` را بکشید و استک را بخوانید.
2. در `classnotebot-log.txt` دنبال تگ‌های `capture` و `recovery` بگردید.
3. بررسی کنید این دو کار حین ضبط انجام نشده باشند: تغییر ساعت کلاس‌ها، تأیید دوم پرمیشن. هر دو الان قفل شده‌اند، پس باید فقط پیام اطلاع‌رسانی بگیرید.
4. فضای آزاد دیسک را ببینید (`df`). زیر ۳۰۰ MB ضبط عمداً شروع نمی‌شود.

جزئیات ریشه‌ای در [`RECORDING-SAFETY.md`](RECORDING-SAFETY.md).

---

## مورد ۳: برنامهٔ جدید اعمال نمی‌شود

محتمل‌ترین علت: `config.json` خارجی روی دستگاه بر asset داخل APK اولویت دارد.

```bat
%ADB% shell cat /sdcard/Android/data/ir.classnotebot/files/config.json
%ADB% shell rm  /sdcard/Android/data/ir.classnotebot/files/config.json
%ADB% shell am force-stop ir.classnotebot
```

بعد از ری‌استارت، در لاگ باید ببینید: `[scheduler] scheduled 7 weekly alarms`.

---

## مورد ۴: آلارم شلیک نمی‌شود

- مجوز `SCHEDULE_EXACT_ALARM` باید فعال باشد.
- بهینه‌سازی باتری برای `ir.classnotebot` باید غیرفعال باشد.
- بلواستک باید روشن بماند؛ با بسته بودن شبیه‌ساز، آلارم وجود ندارد.
- ساعت و منطقهٔ زمانی شبیه‌ساز باید درست باشد (آسیا/تهران).
- بعد از ری‌بوت، `BootReceiver` باید `[boot] alarms rebuilt after boot` را لاگ کند.

---

## مورد ۵: فایل ضبط قابل پخش نیست

| نشانه | معنی |
| --- | --- |
| پسوند `_ناقص.m4a` | فایل با کرش قطع شده و توسط بازیابی علامت خورده (moov atom ندارد) |
| حجم صفر و ناپدید شدن | توسط `cleanupEmptyFiles()` پاک شده |
| فایل وجود ندارد | `discardIfNoAudio = true` بوده و هیچ صدایی شنیده نشده |

فایل‌های `_ناقص` را می‌توان با `ffmpeg` بازسازی کرد:

```bash
ffmpeg -i input_ناقص.m4a -c copy output.m4a
```

---

## مورد ۶: ضبط صدای داخلی اصلاً کار نمی‌کند

اگر `Diagnostics` پیام «این نسخهٔ Android از ضبط صدای داخلی پشتیبانی نمی‌کند» را نشان می‌دهد، نمونهٔ بلواستک روی Android 7 یا 9 است. `AudioPlaybackCapture` از API 29 وجود دارد و هیچ تغییری در کد این را حل نمی‌کند — باید نمونهٔ Android 11 بسازید.

---

## محیط مرجع مناسب (لاگ تأییدشده)

```
[env] Android SDK = 30 (11)
[env] abi = [x86_64, x86, arm64-v8a, armeabi-v7a, armeabi]
[env] webview = com.google.android.webview <version>
[ui] onCreate ok web=true
[scheduler] scheduled 7 weekly alarms
```
