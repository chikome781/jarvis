package ai.jarvis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SessionStateTest {
    private class MemStorage : ChatStorage {
        private var data: String? = null
        override fun load() = data
        override fun save(json: String) { data = json }
    }

    @Test fun `session state always serializes current_task key even when null`() {
        val log = ChatLog(MemStorage())
        val reqIdle = ConverseRequest(utterance = "سلام", sessionState = log.sessionState)
        val jsonIdle = JarvisJson.encodeToString(ConverseRequest.serializer(), reqIdle)
        assertTrue(jsonIdle.contains("\"current_task\""), jsonIdle)

        log.beginTask("اینستاگرام را باز کن")
        assertEquals("اینستاگرام را باز کن", log.sessionState.currentTask)
        log.recordTaskOutcome("اینستاگرام را باز کن", StopReason.DONE, "open_app(Instagram)")
        assertEquals("ok", log.sessionState.lastResult)
        assertEquals(null, log.sessionState.currentTask)
    }
}
