package ai.jarvis.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DuplicateTaskTest {
    private class MemStorage : ChatStorage {
        private var data: String? = null
        override fun load() = data
        override fun save(json: String) { data = json }
    }

    @Test fun `same DONE goal within 5s is flagged duplicate`() {
        var now = 1_000L
        val log = ChatLog(MemStorage(), clock = { now })
        log.beginTask("Setting رو باز کن")
        log.recordTaskOutcome("Setting رو باز کن", StopReason.DONE)
        now = 2_000L
        assertTrue(log.isDuplicateTask("Setting رو باز کن"))
        now = 7_500L
        assertFalse(log.isDuplicateTask("Setting رو باز کن"))
    }
}
