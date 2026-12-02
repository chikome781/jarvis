package ai.jarvis.core

/**
 * Client-side guard rails.
 *
 * The server already validates the plan, but the phone must not trust the
 * network either: a compromised or misconfigured server, or a proxy, could
 * still send something dangerous. These checks run on the device, before any
 * step is executed.
 */
object Guard {

    /** Actions that are genuinely risky/irreversible and always need confirmation. */
    private val riskyActions: Set<String> = setOf(
        "call", "send_sms", "send_whatsapp", "whatsapp_call", "send_email",
        "delete_file", "install_apk", "instagram_post", "instagram_dm", "x_post",
    )

    /** Actions that are harmless navigation/UI operations - NEVER require confirmation. */
    private val harmlessActions: Set<String> = setOf(
        "back", "home", "recents", "close_all_apps", "open_app", "open_settings_page",
        "read_screen", "scroll", "swipe", "wait", "tap_text", "type_text",
        "submit", "clear_text", "open_url", "open_profile", "list_apps",
        "open_notifications", "open_quick_settings", "screenshot", "tap_xy",
        "long_press_text", "long_press_xy", "press_key", "get_device_state",
        "get_battery", "list_files", "copy_to_clipboard", "share_text",
        "media_control", "record_audio", "download_file", "download_audio",
        "open_contact", "set_alarm", "set_timer", "add_calendar_event",
        "set_setting", "set_ringtone", "toggle", "list_apps", "list_files",
        "move_file", "copy_file", "rename_file", "create_folder",
        "x_search", "speak", "notify", "ask_user", "pause_for_user", "finish",
    )

    /** Actions that are never allowed to run automatically at all. */
    val neverAutomatic: Set<String> = setOf("install_apk", "delete_file")

    /** URL schemes the app will open. */
    private val allowedSchemes = setOf("https")

    fun needsConfirmation(step: Step): Boolean {
        // Harmless navigation/UI actions never need confirmation, even if LLM says so.
        if (step.action in harmlessActions) return false
        // Risky actions always need confirmation.
        if (step.action in riskyActions) return true
        // Fallback to ActionSpec's needsConfirmation for any other actions.
        return step.confirmBefore || ActionSpec.of(step.action)?.needsConfirmation == true
    }

    /**
     * Returns null when the step is acceptable, or a human-readable reason
     * when it must be refused.
     */
    fun refuseReason(step: Step): String? {
        val spec = ActionSpec.of(step.action)
            ?: return "اکشن ناشناخته: ${step.action}"

        if (!spec.implemented) {
            return "این قابلیت هنوز پیاده‌سازی نشده است: ${step.action}"
        }

        when (step.action) {
            "open_url" -> {
                val url = step.str("url") ?: return "آدرس خالی است"
                val scheme = url.substringBefore("://", "").lowercase()
                if (scheme !in allowedSchemes) return "فقط آدرس‌های https مجاز هستند"
            }
            "download_file", "download_audio" -> {
                val url = step.str("url")
                if (url != null) {
                    val scheme = url.substringBefore("://", "").lowercase()
                    if (scheme !in allowedSchemes) return "فقط آدرس‌های https مجاز هستند"
                }
            }
            "type_text" -> {
                val text = step.str("text") ?: return "متنی برای تایپ نیست"
                if (text.length > 4000) return "متن برای تایپ بیش از حد بلند است"
            }
        }
        return null
    }

    /** True when the step is safe to run with no confirmation. */
    fun isSafe(step: Step): Boolean = refuseReason(step) == null && !needsConfirmation(step)
}
