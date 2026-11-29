package ai.jarvis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** v3.3 bug D: voice turns done outside the app must show in the in-app chat. */
class ChatLogTest {
    private class MemStorage : ChatStorage {
        var saved: String? = null
        override fun load() = saved
        override fun save(json: String) { saved = json }
    }

    @Test fun `voice service turns survive a process restart and reach the chat`() {
        val disk = MemStorage()
        // VoiceAssistantService (side key, app closed):
        val voice = ChatLog(disk)
        voice.addLine("USER", "اینستاگرام رو باز کن", source = "voice")
        voice.addLine("JARVIS", "انجام شد، اینستاگرام باز است.", source = "voice")
        voice.addTurn("user", "اینستاگرام رو باز کن")
        voice.addTurn("assistant", "انجام شد\n[task: open Instagram] steps: open_app(Instagram) ok; done")

        // One UI kills the process; the app is opened later → a new ChatLog reads the same file.
        val chat = ChatLog(disk)
        assertEquals(listOf("اینستاگرام رو باز کن", "انجام شد، اینستاگرام باز است."), chat.lines.map { it.text })
        assertEquals("voice", chat.lines.first().source)
        assertTrue(chat.recentTurns().last().content.contains("open_app(Instagram) ok"),
            "the typed chat's model history knows what the voice task did")
    }

    @Test fun `caps and clear`() {
        val disk = MemStorage()
        val log = ChatLog(disk, maxLines = 3, maxTurns = 2)
        repeat(5) { log.addLine("USER", "m$it"); log.addTurn("user", "t$it") }
        assertEquals(listOf("m2", "m3", "m4"), log.lines.map { it.text })
        assertEquals(listOf("t3", "t4"), log.turns.map { it.content })
        log.clear()
        assertEquals(0, ChatLog(disk).lines.size)
    }

    @Test fun `a corrupt file does not crash`() {
        val disk = MemStorage().apply { saved = "{not json" }
        assertEquals(0, ChatLog(disk).lines.size)
    }
}
