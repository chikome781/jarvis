package ai.jarvis.app.conversation

import ai.jarvis.core.Step

/** Short Persian labels for steps, shown in the floating pill and spoken in confirmations. */
object StepLabels {
    fun describe(step: Step): String = when (step.action) {
        "open_app" -> "باز کردن ${step.str("app") ?: "برنامه"}"
        "read_screen" -> "خواندن صفحه"
        "screenshot" -> "نگاه به صفحه"
        "tap_text" -> "زدن «${step.str("text") ?: ""}»"
        "tap_xy" -> "زدن روی صفحه"
        "long_press" -> "نگه داشتن"
        "type_text" -> "تایپ «${(step.str("text") ?: "").take(30)}»"
        "scroll" -> "اسکرول"
        "swipe" -> "کشیدن"
        "back" -> "برگشت"
        "home" -> "صفحه‌ی اصلی"
        "call" -> "تماس با ${step.str("contact") ?: step.str("number") ?: ""}"
        "send_sms" -> "پیامک به ${step.str("contact") ?: step.str("number") ?: ""}"
        "open_url" -> "باز کردن لینک"
        "wait" -> "صبر"
        "set_alarm" -> "تنظیم زنگ"
        "set_timer" -> "تنظیم تایمر"
        "finish" -> "تمام"
        else -> step.action.replace('_', ' ')
    }
}
