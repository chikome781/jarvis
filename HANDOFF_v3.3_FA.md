# وضعیت Jarvis و مشکلات باز (۲۰۲۶-۱۱-۲۸)

## معماری فعلی
- اپ اندروید (Kotlin) در `android/`؛ سرور Node در `server/` روی Vercel (پروژه jarvis-relay، آدرس https://jarvis-relay-one.vercel.app).
- مسیر مدل‌ها روی سرور (env):
  - چت متنی: NVIDIA Nemotron 3 Nano Omni (`CONVERSE_PROVIDER=nvidia`، کلید `NVIDIA_API_KEY`)، با بازگشت به Gemini بعد از ۳.۵ ثانیه.
  - صدا (فارسی): Gemini 3 Flash از طریق Kaggle Model Proxy (`KAGGLE_API_TOKEN`) — Nemotron صدای فارسی را درست نمی‌شنود (تست شد).
  - شروع کار روی صفحه یا بعد از خطا: Claude Sonnet 5 از طریق Kaggle (`PLAN_PROVIDER=openai`, `PLAN_MODEL=anthropic/claude-sonnet-5@default`).
  - مراحل معمولی: Nemotron (`STEP_PROVIDER=nvidia`) با بازگشت به Claude.
  - TTS: Edge (`api/tts.py`، صدای fa-IR-FaridNeural، خروجی MP3).

## باگ‌هایی که در تست واقعی روی Galaxy A15 دیده شد (حل نشده)
1. **ادعای دروغ «انجام شد»**: مدل چند مرحله را با `finish` در یک بسته می‌فرستد؛ اپ همه را بدون خواندن دوباره‌ی صفحه اجرا می‌کند. دیالوگ «Their phone number isn't valid» دیده نشد ولی گفت «ارسال شد». راه حل: بعد از هر اقدام تغییردهنده صفحه دوباره خوانده شود؛ `finish` فقط بعد از یک observation تازه و تأیید روی صفحه پذیرفته شود (سمت سرور و AgentLoop)؛ دیالوگ/Toast خطا در observation بیاید.
2. **Enter کار نمی‌کند** (`ScreenController.type`): نتیجه‌ی `ACTION_IME_ENTER` چک نمی‌شود و همیشه موفق برمی‌گرداند. راه حل: اگر صفحه عوض نشد، دکمه‌ی Search/Send کنار فیلد یا کلید Enter کیبورد (پنجره‌ی IME از `getWindows()`) کلیک شود؛ در غیر این صورت خطا برگردد.
3. **ارقام فارسی**: شماره با «۰۹۳۷…» تایپ شد و پیامک سامسونگ قبول نکرد. قبل از تایپ در فیلدهای شماره/عدد، ارقام فارسی/عربی به انگلیسی تبدیل شوند.
4. **تاریخچه**: کارهایی که با صدا از بیرون اپ (VoiceAssistantService) انجام می‌شود در چت اپ ذخیره نمی‌شود.
5. **شنیدن**: شروع/پایان ضبط با حرف زدن هماهنگ نیست (گاهی بعد از شروع دوباره می‌شنود).
6. یک بار نام «علی احمدی» خودسرانه در گیرنده نوشته شد (منشأ نامعلوم؛ احتمالاً کلیک روی پیشنهاد).

## تست
- سرور: `cd server && npm test` (۹۲ تست). اپ: `./gradlew test` (۸۵ تست). هیچ‌کدام سناریوی واقعی گوشی را پوشش نمی‌دهند.
