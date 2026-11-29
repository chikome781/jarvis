# Jarvis v2.1 — تغییرات

## اپ اندروید
- تنظیمات: بخش «هوش مصنوعی (مغز)» — انتخاب Gemini / OpenAI / OpenRouter، فیلد کلید API، فیلد مدل (اختیاری)، دکمه‌ی «تست اتصال».
- کلید با AES-GCM در Android Keystore رمز می‌شود (`data/KeyVault.kt`)؛ فقط متن رمزشده ذخیره می‌شود.
- هر درخواست هدرهای `X-AI-Provider`، `X-AI-Key`، `X-AI-Model` را به سرور خودت می‌فرستد. اگر کلید خالی باشد، سرور از کلید خودش (env) استفاده می‌کند.
- سقف مراحل پیش‌فرض ۴۰ (قابل تنظیم ۵ تا ۱۰۰) برای کارهای چندصفحه‌ای مثل سفارش اسنپ‌فود.

## سرور (Vercel)
- کلید/ارائه‌دهنده/مدل از هدرهای اپ، فقط برای همان درخواست؛ ذخیره یا لاگ نمی‌شود.
- اسکرین‌شات صفحه حالا واقعاً به مدل فرستاده می‌شود (Gemini و OpenAI/OpenRouter) برای صفحه‌هایی که درخت Accessibility ندارند.
- `MAX_ITERATIONS` پیش‌فرض ۴۰.
- قانون پرداخت: تا صفحه‌ی درگاه و انتخاب کارت می‌رود، بعد `pause_for_user`؛ رمز پویا و دکمه‌ی پرداخت فقط با خودت.
- ۶۲ تست سرور سبز (`npm test`).

## بیلد
- `.github/workflows/build.yml`: با هر push، تست سرور + بیلد APK دیباگ روی GitHub Actions؛ APK در بخش Artifacts.
- دستی: `cd android && ./gradlew assembleDebug` (JDK 17 + Android SDK 35).
- سرور: پوشه‌ی `server` را روی Vercel دیپلوی کن و `JARVIS_DEVICE_TOKEN` را تنظیم کن (`server/.env.example`).
