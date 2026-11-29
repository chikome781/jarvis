package ai.jarvis.app.conversation

import ai.jarvis.app.ui.UiLang
import ai.jarvis.core.Step

/** Short labels for steps (UI language), shown in the pill, the live line and confirmations. */
object StepLabels {
    fun describe(step: Step): String = describe(step, UiLang.isFa())
    fun describe(step: Step, persian: Boolean): String = if (persian) fa(step) else en(step)

    private fun fa(step: Step): String = when (step.action) {
        "open_app" -> "باز کردن ${step.str("app") ?: "برنامه"}"
        "read_screen" -> "خواندن صفحه"
        "screenshot" -> "نگاه به صفحه"
        "tap_text" -> "زدن «${step.str("text") ?: ""}»"
        "tap_xy" -> "زدن روی صفحه"
        "long_press_text" -> "نگه داشتن"
        "long_press_xy" -> "نگه داشتن روی صفحه"
        "open_notifications" -> "باز کردن اعلان‌ها"
        "open_quick_settings" -> "تنظیمات سریع"
        "submit" -> "تأیید و ارسال"
        "clear_text" -> "پاک کردن متن"
        "recents" -> "برنامه‌های اخیر"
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

    private fun en(step: Step): String = when (step.action) {
        "open_app" -> "Opening ${step.str("app") ?: "app"}"
        "read_screen" -> "Reading the screen"
        "screenshot" -> "Looking at the screen"
        "tap_text" -> "Tapping “${step.str("text") ?: ""}”"
        "tap_xy" -> "Tapping the screen"
        "long_press_text" -> "Long-pressing"
        "long_press_xy" -> "Long-pressing screen"
        "open_notifications" -> "Opening notifications"
        "open_quick_settings" -> "Opening quick settings"
        "submit" -> "Submitting"
        "clear_text" -> "Clearing text"
        "recents" -> "Recent apps"
        "type_text" -> "Typing “${(step.str("text") ?: "").take(30)}”"
        "scroll" -> "Scrolling"
        "swipe" -> "Swiping"
        "back" -> "Going back"
        "home" -> "Home screen"
        "call" -> "Calling ${step.str("contact") ?: step.str("number") ?: ""}"
        "send_sms" -> "Texting ${step.str("contact") ?: step.str("number") ?: ""}"
        "open_url" -> "Opening a link"
        "wait" -> "Waiting"
        "set_alarm" -> "Setting an alarm"
        "set_timer" -> "Setting a timer"
        "finish" -> "Done"
        else -> step.action.replace('_', ' ')
    }
}
