package ai.jarvis.core

/** Recents / screen verification helpers (#10). */
object ScreenActions {
    private val EMPTY_MESSAGES = listOf(
        "no recent", "no recently used", "هیچ برنامه", "برنامه اخیری نیست", "اخیر خالی", "مورد اخیری وجود ندارد",
    )
    private val SYSTEM_CONTROLS = setOf(
        "close all", "clear all", "بستن همه", "پاک کردن همه", "بستن تمام برنامه ها",
        "بستن تمام برنامه‌ها", "search", "جستجو", "recent", "موارد اخیر",
    )
    private val IGNORE_IDS = listOf("navigation", "status_bar", "clear_all", "close_all", "search")

    fun verifiedEmpty(nodes: List<UiNode>, @Suppress("UNUSED_PARAMETER") knownAppLabels: Collection<String> = emptyList()): Boolean {
        val flat = mutableListOf<UiNode>()
        nodes.forEach { it.walk { n -> flat += n } }
        if (flat.any { n -> n.visible && n.label?.lowercase()?.let { lab -> EMPTY_MESSAGES.any { lab.contains(it) } } == true }) {
            return true
        }
        val cards = flat.count { n ->
            if (!n.visible) return@count false
            val id = n.resId?.substringAfterLast('/')?.lowercase().orEmpty()
            if (IGNORE_IDS.any { id.contains(it) }) return@count false
            val lab = n.label?.trim()?.lowercase().orEmpty()
            if (lab in SYSTEM_CONTROLS) return@count false
            val isTaskId = id.contains("task") || id.contains("recents_card") || id.contains("snapshot")
            (isTaskId && (n.clickable || lab.isNotEmpty())) || (n.clickable && lab.isNotEmpty())
        }
        return cards == 0
    }
}
