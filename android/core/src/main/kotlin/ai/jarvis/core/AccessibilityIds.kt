package ai.jarvis.core

/**
 * v3.1 — parses Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
 * ("pkg/cls:pkg2/.Short:...") the way ComponentName.unflattenFromString does,
 * so "is Jarvis's accessibility service enabled?" is answered correctly for
 * both the full and the short class form (the v3.0 banner bug).
 */
object AccessibilityIds {
    fun parse(entry: String): Pair<String, String>? {
        val e = entry.trim()
        val slash = e.indexOf('/')
        if (slash <= 0 || slash == e.length - 1) return null
        val pkg = e.substring(0, slash)
        var cls = e.substring(slash + 1)
        if (cls.startsWith(".")) cls = pkg + cls
        return pkg to cls
    }

    fun isEnabled(raw: String?, pkg: String, cls: String): Boolean =
        raw.orEmpty().split(':').mapNotNull { parse(it) }.any { (p, c) -> p == pkg && c == cls }
}
