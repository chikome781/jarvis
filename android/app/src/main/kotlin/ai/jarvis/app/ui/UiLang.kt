package ai.jarvis.app.ui

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * v3.1 — the app's UI language (English by default, Persian optional),
 * stored with AndroidX per-app locales (Android 13+: the system's per-app
 * language; older: AppCompat's own storage). Voice replies are separate:
 * Jarvis answers in the language the user speaks.
 */
object UiLang {
    const val EN = "en"
    const val FA = "fa"

    fun current(): String {
        val l = AppCompatDelegate.getApplicationLocales()
        return if (!l.isEmpty && l[0]?.language == FA) FA else EN
    }

    fun isFa(): Boolean = current() == FA

    fun set(tag: String) {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(if (tag == FA) FA else EN))
    }

    /** First run: make English the explicit default (even on a Persian phone). */
    fun ensureDefault() {
        if (AppCompatDelegate.getApplicationLocales().isEmpty) set(EN)
    }
}
