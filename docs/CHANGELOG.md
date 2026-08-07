# تاریخ تکامل نسخه‌ها

همهٔ نسخه‌ها روی شاخهٔ `main` و با Application ID ثابت `ir.classnotebot`.

---

## 2.4-stable — `versionCode 15`

**دو کامیت:** `bb43dde` (تنطیمات و نسخه) و `74f9bcf` (منطق ضبط)

نسخهٔ حل ریشه‌ای کرش دقیقهٔ ۲۰. جزئیات کامل در [`RECORDING-SAFETY.md`](RECORDING-SAFETY.md).

### افزوده‌شده

- `CaptureService.isBusy()` و فلگ `finishing` — قفل تک‌ضبطی واقعی که پنجرهٔ finalize را هم پوشش می‌دهد.
- قفل تأیید دوم پرمیشن در `initProjection`.
- Watchdog ۶۰ ثانیه‌ای: تشخیص متوقف‌شدن رشد فایل و کمبود فضای دیسک.
- بررسی فضای دیسک قبل از شروع ضبط با `getUsableSpace()`.
- `recording-state.txt` و `recoverAfterCrash()` — علامت‌گذاری فایل ناقص با پسوند `_ناقص.m4a`.
- `cleanupEmptyFiles()` — پاک‌سازی فایل‌های صفر بایتی آرشیو.
- `Scheduler.flushPending()` و `Scheduler.hasPending()`.
- debounce ۹۰ ثانیه‌ای در `AlarmReceiver`.
- چهار کلید جدید config: `watchdogSeconds`، `watchdogStallChecks`، `minFreeSpaceWarnMb`، `minFreeSpaceStopMb`.

### تغییریافته

- `Scheduler.schedule()` در زمان ضبط دیگر جدول آلارم را بازسازی نمی‌کند؛ بدنهٔ قدیم به `build()` خصوصی منتقل شد.
- `stopRecording()` دیگر فوراً `recorder = null` نمی‌کند؛ تایم‌اوت ۲۰ ثانیه‌ای برای رهایی از gap اضافه شد.
- `rollOver` با `pendingLabel` / `pendingEndMs` کار می‌کند، نه دستکاری `endAtMs` رکوردر زنده.
- برنامهٔ هفتگی بازنگری شد (جدول کامل در [`CONFIG.md`](CONFIG.md)).

### رفع شده

- کرش کشنده حین ضبط وقتی پرمیشن دوبار تأیید می‌شد.
- شروع ضبط جدید روی `MediaMuxer` در حال finalize.
- فایل نیمه‌کارهٔ بدون moov atom که قابل پخش نبود.
- حلقهٔ مرگ سرویس sticky که باعث می‌شد برنامه حتی بعد از Force Stop بالا نیاید.

---

## 2.3-webview-safe — `versionCode 14`

**کامیت:** `1074d15` (و `e46d2c9`)

- WebView در کد ساخته می‌شود، نه inflate از XML.
- `createWebViewSafely()` و مسیر کاملاً fallback وقتی WebView provider وجود ندارد — برنامه بالا می‌آید و علت را می‌گوید.
- گزارش `[env] webview = ...` در لاگ شروع برنامه.

> این نسخه کرش لانچ را حل کرد ولی نبود WebView را **درمان نمی‌کند**؛ صفحهٔ سامانه بدون provider لود نمی‌شود.

---

## 2.2-crash-safe — `versionCode 13`

**کامیت:** `8985e9f` و `0c6b475`

- توقف حلقهٔ مرگ سرویس sticky.
- سخت‌سازی مسیر راه‌اندازی `MainActivity` تا state خراب صفحه را سفید نکند.
- هندلر کرش سراسری در `App.java` و نوشتن `crash-last.txt`.
- نگه‌داشتن Application ID اصلی.

---

## 2.0-final-main — `versionCode 11`

**کامیت:** `facd31c`

- بیلد نهایی شاخهٔ اصلی با Application ID اصلی.

---

## 1.9

**کامیت:** `c3a1adb`

- اولین تلاش برای مقاومت در برابر تأیید مکرر پرمیشن ضبط — ناکافی بود، چون projection قبلی همچنان swap می‌شد. راه‌حل قطعی در 2.4 آمد.

---

## خلاصهٔ مسیر

```
1.9  → تلاش اول روی پرمیشن مکرر        (ناکافی)
2.0  → تثبیت بیلد و Application ID
2.2  → مقاومت در برابر کرش لانچ و ثبت کرش
2.3  → مقاومت در برابر نبود WebView سیستم
2.4  → حل ریشه‌ای کرش ضبط + برنامهٔ جدید  ← فعلی
```
