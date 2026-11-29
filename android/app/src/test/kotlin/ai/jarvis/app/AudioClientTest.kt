package ai.jarvis.app

import ai.jarvis.app.net.BridgeClient
import ai.jarvis.core.Turn
import ai.jarvis.core.voice.Wav
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** v3.1: recorded audio goes to the server; transcript + Persian reply come back in one call. */
class AudioClientTest {
    private lateinit var server: MockWebServer
    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown() }
    private fun client() = BridgeClient(TestSettings(server.url("/").toString().trimEnd('/'), "tok"))
    private val wav = Wav.encode(ShortArray(1600) { (it % 200 - 100).toShort() })

    @Test fun `converseAudio sends base64 wav and parses transcript and reply`() = runTest {
        server.enqueue(MockResponse().setBody(
            """{"transcript":"فارسی صحبت کن","lang":"fa","empty":false,"reply_text":"باشه عرفان!","intent":"chat","task_goal":"","end_conversation":false}""",
        ))
        val r = client().converseAudio(wav, listOf(Turn("user", "سلام")), "fa-IR", "عرفان")
        assertEquals("فارسی صحبت کن", r.transcript)
        assertEquals("fa", r.lang)
        assertEquals("باشه عرفان!", r.replyText)
        assertFalse(r.isTask)
        val req = server.takeRequest()
        assertEquals("/api/converse", req.path)
        val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("audio/wav", body["audioMime"]!!.jsonPrimitive.content)
        val audio = java.util.Base64.getDecoder().decode(body["audio"]!!.jsonPrimitive.content)
        assertTrue(audio.contentEquals(wav))
        assertEquals("", body["utterance"]!!.jsonPrimitive.content)
    }

    @Test fun `empty audio turn is reported as empty`() = runTest {
        server.enqueue(MockResponse().setBody("""{"transcript":"","empty":true,"reply_text":"","intent":"chat"}"""))
        val r = client().converseAudio(wav, emptyList(), "fa-IR", "عرفان")
        assertTrue(r.empty)
    }

    @Test fun `stt posts audio to api stt`() = runTest {
        server.enqueue(MockResponse().setBody("""{"transcript":"وایسا","lang":"fa","empty":false}"""))
        val r = client().stt(wav)
        assertEquals("وایسا", r.transcript)
        assertEquals("/api/stt", server.takeRequest().path)
    }
}
