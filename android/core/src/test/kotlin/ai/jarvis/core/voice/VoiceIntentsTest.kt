package ai.jarvis.core.voice

import ai.jarvis.core.ConversationHistory
import ai.jarvis.core.ConverseResponse
import ai.jarvis.core.JarvisJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceIntentsTest {

    @Test
    fun goodbye() {
        for (s in listOf("خدافظ", "خداحافظ", "باشه خداحافظ!", "مرسی، خدافظ", "خدا حافظ", "شب بخير", "bye")) {
            assertTrue(VoiceIntents.isGoodbye(s), s)
        }
        for (s in listOf("", "سلام", "به علی بگو خداحافظ", "یه پیام بفرست خدافظ", "ساعت چنده؟", "فعلا صبر کن")) {
            assertFalse(VoiceIntents.isGoodbye(s), s)
        }
    }

    @Test
    fun stop() {
        for (s in listOf("بسه", "وایسا!", "جارویس وایسا", "بس کن دیگه", "stop", "صبر کن")) assertTrue(VoiceIntents.isStop(s), s)
        for (s in listOf("بستنی بخر", "ادامه بده", "")) assertFalse(VoiceIntents.isStop(s), s)
    }

    @Test
    fun yesNo() {
        assertEquals(true, VoiceIntents.yesNo("آره بفرست"))
        assertEquals(true, VoiceIntents.yesNo("باشه"))
        assertEquals(false, VoiceIntents.yesNo("نه"))
        assertEquals(false, VoiceIntents.yesNo("نه نفرست"))
        assertNull(VoiceIntents.yesNo("نمی‌دونم والا"))
    }

    @Test
    fun `converse response decodes the server wire shape`() {
        val r = JarvisJson.decodeFromString(
            ConverseResponse.serializer(),
            """{"requestId":"x","mode":"converse","reply_text":"باشه","intent":"task","task_goal":"آلارم ۷","end_conversation":false,"usage":{}}""",
        )
        assertTrue(r.isTask)
        assertEquals("آلارم ۷", r.taskGoal)
        val chat = JarvisJson.decodeFromString(ConverseResponse.serializer(), """{"reply_text":"سلام","intent":"chat"}""")
        assertFalse(chat.isTask)
    }

    @Test
    fun `history is capped`() {
        val h = ConversationHistory(maxTurns = 3)
        repeat(5) { h.add("user", "m$it") }
        h.add("assistant", "  ")
        assertEquals(3, h.size)
        assertEquals("m4", h.recent(1).single().content)
    }
}
