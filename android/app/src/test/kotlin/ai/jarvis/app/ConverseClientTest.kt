package ai.jarvis.app

import ai.jarvis.app.net.BridgeClient
import ai.jarvis.app.net.BridgeException
import ai.jarvis.app.voice.Speaker
import ai.jarvis.core.ConverseRequest
import ai.jarvis.core.Turn
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** v3.0: /api/converse and /api/tts through the real OkHttp client. */
class ConverseClientTest {

    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown() }

    private fun client() = BridgeClient(TestSettings(server.url("/").toString().trimEnd('/'), "tok"))

    @Test
    fun `converse sends history and token and parses a task`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"requestId":"r","mode":"converse","reply_text":"باشه","intent":"task","task_goal":"واتساپ را باز کن","end_conversation":false,"usage":{}}""",
        ))
        val r = client().converse(ConverseRequest("واتساپ رو باز کن", listOf(Turn("user", "سلام"), Turn("assistant", "سلام عرفان"))))
        assertTrue(r.isTask)
        assertEquals("واتساپ را باز کن", r.taskGoal)
        val req = server.takeRequest()
        assertEquals("/api/converse", req.path)
        assertEquals("Bearer tok", req.getHeader("Authorization"))
        val body = req.body.readUtf8()
        assertTrue(body.contains("\"history\""))
        assertTrue(body.contains("سلام عرفان"))
    }

    @Test(expected = BridgeException::class)
    fun `converse 401 becomes a readable error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"bad_token"}"""))
        client().converse(ConverseRequest("سلام"))
    }

    @Test
    fun `tts returns the wav bytes`() = runTest {
        val wav = ByteArray(100) { it.toByte() }
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wav)))
        val bytes = client().tts("سلام", "Charon", "fa-IR")
        assertEquals(100, bytes.size)
        val req = server.takeRequest()
        assertEquals("/api/tts", req.path)
        assertTrue(req.body.readUtf8().contains("Charon"))
    }

    @Test
    fun `long speech is chunked at sentence ends`() {
        val text = (1..40).joinToString(" ") { "این جمله‌ی شماره‌ی $it است." }
        val chunks = Speaker.chunk(text, 200)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 200 })
        assertEquals(text.replace(" ", ""), chunks.joinToString("").replace(" ", ""))
    }
}
