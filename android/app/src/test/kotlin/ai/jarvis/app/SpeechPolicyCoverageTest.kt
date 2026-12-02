package ai.jarvis.app

import ai.jarvis.core.ConverseResponse
import ai.jarvis.core.RunResult
import ai.jarvis.core.StopReason
import ai.jarvis.core.voice.TurnSpeech
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SpeechPolicyCoverageTest {
    private fun appSrcDir(): File =
        listOf(File("src/main/kotlin/ai/jarvis/app"), File("android/app/src/main/kotlin/ai/jarvis/app"))
            .first { it.isDirectory }

    @Test
    fun `every ConverseResponse consumer routes speech through TurnSpeech`() {
        val root = appSrcDir()
        val consumers = root.walkTopDown().filter { f ->
            if (!f.isFile || f.extension != "kt" || f.name == "BridgeClient.kt") return@filter false
            val t = f.readText()
            t.contains("ConverseResponse") || t.contains(".converse(") || t.contains(".converseAudio(")
        }.toList()
        assertTrue("Expected at least 2 ConverseResponse consumers, found ${consumers.map { it.name }}", consumers.size >= 2)
        for (file in consumers) {
            val txt = file.readText()
            assertTrue("${file.name} must call TurnSpeech.decide", txt.contains("TurnSpeech.decide("))
            assertFalse("${file.name} must not speak raw resp.replyText", txt.contains("speak(resp.replyText"))
            assertFalse("${file.name} must not add raw resp.replyText to VoiceSession", txt.contains("VoiceSession.add(VoiceSession.Kind.JARVIS, resp.replyText)"))
        }
    }

    @Test
    fun `task turn never emits pre-announcement or done filler`() {
        val resp = ConverseResponse("باشه عرفان، الان تنظیمات رو باز می‌کنم.", "task", "تنظیمات رو باز کن")
        assertFalse(TurnSpeech.decide(resp, null).speak)
        assertFalse(TurnSpeech.decide(resp, RunResult(StopReason.DONE, "انجام شد، برنامه تنظیمات باز شد.", emptyList(), 1)).speak)
        assertFalse(TurnSpeech.decide(resp, RunResult(StopReason.CANCELLED, "", emptyList(), 1)).speak)
    }
}
