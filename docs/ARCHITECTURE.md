# معماری ClassNoteBot

نسخهٔ مرجع این سند: **2.4-stable** (`versionCode 15`).

## نمای کلی

برنامه سه لایه دارد و هیچ کتابخانهٔ خارجی ندارد:

```
┌───────────────────────────────────────────────────────────┐
│  لایهٔ زمان‌بندی      Scheduler · AlarmReceiver · BootReceiver │
│  آلارم دقیق هفتگی، بیدارکردن برنامه ۲ دقیقه قبل از کلاس        │
└───────────────────────┬───────────────────────────────────┘
                        ▼
┌───────────────────────────────────────────────────────────┐
│  لایهٔ اتوماسیون      MainActivity · AutoRunner · Automation │
│  WebView + پل‌های JS: LoginJs · ArchiveJs · ArchivePlayJs    │
│  RoomWatch · Credentials · TextNormalizer                  │
└───────────────────────┬───────────────────────────────────┘
                        ▼
┌───────────────────────────────────────────────────────────┐
│  لایهٔ ضبط            CaptureService (Foreground) · AacRecorder │
│  MediaProjection → AudioRecord → MediaCodec AAC → MediaMuxer │
└───────────────────────────────────────────────────────────┘
```

## نقش هر کلاس

| کلاس | حجم | مسئولیت |
| --- | --- | --- |
| `MainActivity` | ~46 KB | تنها Activity برنامه. WebView را **در کد** می‌سازد (نه inflate از XML) تا نبود WebView سیستم باعث کرش لانچ نشود. میزبان دکمه‌های کنترل، دریافت آلارم با `deliverAuto(Intent)`، مدیریت دیالوگ اجازهٔ ضبط. |
| `AutoRunner` | ~36 KB | مغز اتوماسیون. مراحل ورود، پیمایش، پیدا کردن کلاس، ورود به جلسه و شروع ضبط را به‌صورت گام‌به‌گام با تایم‌اوت و تلاش مجدد اجرا می‌کند. |
| `Automation` | ~7.5 KB | کمکی‌های اجرای JS و انتظار برای شرط‌ها در WebView. |
| `CaptureService` | ~23 KB | سرویس Foreground با `foregroundServiceType=mediaProjection`. صاحب انحصاری MediaProjection، چرخهٔ حیات ضبط، watchdog، بازیابی پس از کرش، انتشار فایل. |
| `AacRecorder` | ~11 KB | ضبط واقعی: `AudioRecord` روی خروجی playback → انکد AAC → `MediaMuxer` به `.m4a`. رابط `Listener` با `onLevel` / `onError` / `onFinished`. متد `stop()` فقط `running=false` می‌گذارد؛ بسته‌شدن واقعی در thread ضبط با drain و EOS تا ۵ ثانیه انجام می‌شود. |
| `Scheduler` | ~9 KB | ساخت آلارم‌های هفتگی از `config.json`، محاسبهٔ `currentSlot` / `nextOccurrence`، و از 2.4 به بعد **به‌تعویق‌انداختن بازسازی آلارم‌ها در زمان ضبط**. |
| `AlarmReceiver` | ~2.2 KB | دریافت آلارم کلاس، debounce ۹۰ ثانیه‌ای برای جلوگیری از اجرای تکراری، تحویل به Activity یا استارت آن، بازسازی آلارم بعدی. |
| `BootReceiver` | ~0.6 KB | بازسازی آلارم‌ها بعد از ری‌بوت دستگاه. |
| `App` | ~2.1 KB | هندلر کرش سراسری؛ استک را در `crash-last.txt` می‌نویسد تا برنامه «بی‌دلیل» نمیرد. |
| `AppConfig` | ~3.3 KB | خواندن و ادغام config: **فایل خارجی بر asset اولویت دارد**. |
| `ScheduleEditorActivity` | ~18 KB | ویرایشگر گرافیکی درس‌ها و ساعت‌ها؛ خروجی را در config خارجی می‌نویسد. |
| `ArchiveJs` / `ArchivePlayJs` | ~5.9 / ~8.6 KB | پل JS برای فهرست آرشیو جلسات و پخش/ورود به جلسهٔ آرشیوی. |
| `LoginJs` | ~4 KB | پل JS پرکردن فرم ورود. |
| `Credentials` | ~5.7 KB | ذخیره و بازخوانی نام کاربری و رمز. |
| `RoomWatch` | ~4.3 KB | پایش وضعیت اتاق جلسه و تشخیص خروج/قطع‌شدن. |
| `TextNormalizer` | ~2.2 KB | نرمال‌سازی متن فارسی (ی/ک، اعداد، فاصله‌ها) برای تطبیق نام درس‌ها. |
| `Diagnostics` | ~2.2 KB | گزارش محیط: نسخهٔ Android، دستگاه، ABI، WebView، و پشتیبانی یا نبود `AudioPlaybackCapture`. |
| `ErrorLog` | ~2.9 KB | لاگ متنی پیوسته در `classnotebot-log.txt` با تگ‌های `env` / `ui` / `scheduler` / `capture` / `recovery` / `crash`. |

## جریان کامل یک جلسه

```
AlarmReceiver (T-2 دقیقه)
  ├─ debounce: اگر همین درس در ۹۰ ثانیهٔ گذشته اجرا شده → نادیده بگیر
  ├─ MainActivity زنده است؟ → deliverAuto(Intent)
  │  در غیر این صورت → am start با ACTION_AUTORUN
  └─ Scheduler.schedule()  ← اگر ضبط در جریان است، به تعویق می‌افتد
        │
        ▼
MainActivity → AutoRunner
  ├─ لاگین (LoginJs + Credentials)
  ├─ پیدا کردن درس با TextNormalizer روی aliasها
  ├─ ورود به جلسه، انتظار تا waitForHostMinutes
  └─ startService(CaptureService, ACTION_START, EXTRA_LABEL, EXTRA_END_MILLIS)
        │
        ▼
CaptureService
  ├─ isBusy()؟ → تکراری را رد کن یا roll نرم انجام بده
  ├─ چک فضای دیسک (زیر ۳۰۰MB شروع نکن)
  ├─ نوشتن recording-state.txt
  ├─ AacRecorder.start() + WakeLock + نوتیفیکیشن
  ├─ watchdog هر ۶۰ ثانیه: فضای دیسک + رشد حجم فایل
  └─ توقف (پایان بازه / سکوت / سقف سخت / watchdog)
        ├─ finishing = true، بدون null کردن recorder
        ├─ AacRecorder drain + EOS + بستن muxer
        └─ onFinished → publishToMusic → پاک‌کردن state → Scheduler.flushPending
```

## قراردادهای CaptureService

**Actionها:** `init` · `start` · `stop` · `stopDiscard` · `restart` · `roll`

**Extraها:** `EXTRA_RESULT_CODE` · `EXTRA_RESULT_DATA` · `EXTRA_LABEL` · `EXTRA_END_MILLIS`

**نوتیفیکیشن:** کانال `classnotebot`، شناسهٔ `1001`

**اینوریانت‌های حیاتی (نباید شکسته شوند):**

1. در هر لحظه حداکثر **یک** `MediaProjection` و **یک** `AacRecorder` زنده است.
2. تا زمانی که `onFinished` صدا زده نشده، `recorder` نباید `null` شود.
3. `finishing == true` یعنی هیچ ضبط جدیدی مجاز نیست.
4. جدول آلارم‌ها هرگز حین ضبط بازسازی نمی‌شود.
5. `initProjection` وقتی projection موجود است، درخواست جدید را کامل نادیده می‌گیرد.

## مسیر خروجی فایل

```
مرحلهٔ خام:   Android/data/ir.classnotebot/files/Music/ClassNoteBot/<slug>_yyyy-MM-dd_HH-mm.m4a
مرحلهٔ نهایی: Music/ClassNoteBot/<همان نام>            (از طریق MediaStore)
فایل ناقص:   <همان نام>_ناقص.m4a                       (توسط بازیابی پس از کرش)
```
