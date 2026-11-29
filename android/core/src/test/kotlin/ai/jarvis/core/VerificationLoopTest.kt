package ai.jarvis.core

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * v3.3 — the verify-after-act loop, reproducing Erfan's Galaxy A15 runs:
 * Samsung Messages, «علی احمدی رو پاک کن به جاش این شماره رو بزن ۰۹۳۷۳۱۱۷۸۸۸».
 */
class VerificationLoopTest {

    private fun step(action: String, vararg p: Pair<String, String>) =
        Step(action, p.associate { it.first to JsonPrimitive(it.second) })

    private class ScriptedPlanner(vararg rs: PlanResponse) : Planner {
        private val queue = rs.toMutableList()
        val requests = mutableListOf<PlanRequest>()
        override suspend fun plan(request: PlanRequest): PlanResponse {
            requests += request
            return if (queue.isEmpty()) PlanResponse(speech = "", steps = emptyList(), done = true) else queue.removeAt(0)
        }
    }

    private class Speech : Ui {
        val spoken = mutableListOf<String>()
        override suspend fun say(text: String) { spoken += text }
        override suspend fun askUser(question: String, options: List<String>, secret: Boolean): String? = null
        override suspend fun onStep(step: Step, outcome: StepOutcome) {}
    }

    /**
     * A tiny Samsung Messages: typing Persian digits into the recipient box
     * pops One UI's "Can't add recipient" dialog; OK closes it. The screen is
     * rendered by the real ScreenRenderer, like the accessibility service does.
     */
    private class SamsungMessages : Device {
        var dialog = false
        var recipient = "علی احمدی"
        val executed = mutableListOf<String>()
        var observes = 0

        private fun windows(): List<UiWindow> {
            val app = UiWindow(pkg = "com.samsung.android.messaging", layer = 1, l = 0, t = 0, r = 1080, b = 2340,
                root = UiNode(l = 0, t = 0, r = 1080, b = 2340, children = listOf(
                    UiNode(text = "New conversation", l = 40, t = 80, r = 600, b = 160),
                    UiNode(editable = true, text = recipient, hint = "Enter recipient", l = 120, t = 200, r = 900, b = 280),
                )))
            val dlg = UiWindow(pkg = "com.samsung.android.messaging", layer = 2, active = true, l = 40, t = 1500, r = 1040, b = 2250,
                root = UiNode(resId = "android:id/parentPanel", l = 40, t = 1500, r = 1040, b = 2250, children = listOf(
                    UiNode(text = "Can't add recipient", resId = "android:id/alertTitle", l = 80, t = 1540, r = 1000, b = 1620),
                    UiNode(text = "Their phone number isn't valid.", resId = "android:id/message", l = 80, t = 1640, r = 1000, b = 1760),
                    UiNode(text = "OK", className = "android.widget.Button", clickable = true, resId = "android:id/button1", l = 800, t = 2120, r = 1000, b = 2220),
                )))
            return if (dialog) listOf(app, dlg) else listOf(app)
        }

        override suspend fun execute(step: Step): StepOutcome {
            executed += step.action
            return when (step.action) {
                "read_screen" -> observe()
                "clear_text" -> { recipient = ""; StepOutcome(step, true, data = "cleared") }
                "type_text" -> {
                    val t = step.str("text")!!
                    recipient = t
                    if (Digits.hasNonAsciiDigits(t)) dialog = true // what One UI did with «۰۹۳۷…»
                    StepOutcome(step, true, data = "typed ${t.length} chars")
                }
                "tap_text" -> if (step.str("text") == "OK" && dialog) { dialog = false; StepOutcome(step, true, data = "tapped \"OK\"") }
                    else StepOutcome(step, true, data = "tapped")
                else -> StepOutcome(step, true)
            }
        }

        override suspend fun observe(): StepOutcome {
            observes++
            val r = ScreenRenderer.render(windows(), 1080, 2340)
            return StepOutcome(Step("read_screen"), true, data = r.text, alert = r.alert)
        }

        override suspend fun deviceState() = JsonObject(mapOf("foregroundApp" to JsonPrimitive("com.samsung.android.messaging")))
        override fun needsConfirmation(step: Step) = false
        override suspend fun confirm(step: Step) = true
    }

    private val falseClaim = "انجام شد، پیام با شماره جدید ارسال شد"

    @Test fun `finish batched with actions is not spoken - the screen is read and the dialog reaches the next call`() = runTest {
        val planner = ScriptedPlanner(
            PlanResponse(speech = falseClaim, done = true, steps = listOf(
                step("clear_text"),
                step("type_text", "text" to "۰۹۳۷۳۱۱۷۸۸۸"),
                step("finish", "summary" to falseClaim),
            )),
        )
        val device = SamsungMessages()
        val ui = Speech()
        val result = AgentLoop(planner, device, ui).run("علی احمدی رو پاک کن به جاش این شماره رو بزن ۰۹۳۷۳۱۱۷۸۸۸")

        assertTrue(ui.spoken.none { it.contains("ارسال شد") && !it.contains("نشد") }, "false success spoken: ${ui.spoken}")
        assertEquals(listOf("clear_text", "type_text"), device.executed, "both steps ran, finish did not end the run")
        assertTrue(planner.requests.size >= 2, "the model was asked again after acting")

        val second = planner.requests[1]
        val obs = assertNotNull(second.observation)
        assertEquals(true, obs.fresh)
        assertEquals("Can't add recipient / Their phone number isn't valid.", obs.alert)
        assertTrue(obs.data!!.contains("Their phone number isn't valid."), obs.data)
        assertTrue(Regex("""button "OK" id=button1 .*C""").containsMatchIn(obs.data!!), "OK must be a tappable node:\n${obs.data}")
        assertTrue(second.history.any { it.content.startsWith("[verify]") && it.content.contains("NOT done") })

        // The model gave up without another claim → the run ends honestly, not "sent".
        assertEquals(StopReason.DONE, result.reason)
        assertFalse(result.speech.contains("ارسال شد") && !result.speech.contains("نشد"))
    }

    @Test fun `a repeated success claim next to the error dialog is replaced by what is on screen`() = runTest {
        val planner = ScriptedPlanner(
            PlanResponse(speech = "باشه", steps = listOf(step("clear_text"), step("type_text", "text" to "۰۹۳۷۳۱۱۷۸۸۸"))),
            PlanResponse(speech = "", steps = listOf(step("finish", "summary" to falseClaim))), // insists
        )
        val ui = Speech()
        val result = AgentLoop(planner, SamsungMessages(), ui).run("شماره رو بزن")
        assertEquals(StopReason.DONE, result.reason)
        assertTrue(result.speech.startsWith("انجام نشد"), result.speech)
        assertTrue(result.speech.contains("Their phone number isn't valid."), result.speech)
        assertTrue(result.verified)
        assertFalse(ui.spoken.contains(falseClaim))
    }

    @Test fun `pressing OK on the dialog then typing ascii digits finishes verified`() = runTest {
        val planner = ScriptedPlanner(
            PlanResponse(speech = "باشه", steps = listOf(step("clear_text"), step("type_text", "text" to "۰۹۳۷۳۱۱۷۸۸۸"))),
            PlanResponse(speech = "", steps = listOf(step("tap_text", "text" to "OK"))),
            PlanResponse(speech = "", steps = listOf(step("type_text", "text" to "09373117888"))),
            PlanResponse(speech = "", steps = listOf(step("finish", "summary" to "انجام شد، شماره ۰۹۳۷۳۱۱۷۸۸۸ نوشته شد"))),
        )
        val device = SamsungMessages()
        val ui = Speech()
        val result = AgentLoop(planner, device, ui).run("شماره رو بزن")
        assertEquals(StopReason.DONE, result.reason)
        assertTrue(result.verified)
        assertEquals("انجام شد، شماره ۰۹۳۷۳۱۱۷۸۸۸ نوشته شد", result.speech)
        // every call after an action carried a fresh screen
        planner.requests.drop(1).forEach { assertEquals(true, it.observation?.fresh, "stale observation in $it") }
        assertNull(planner.requests.last().observation?.alert, "dialog gone after OK")
        assertEquals("09373117888", device.recipient)
    }

    @Test fun `a chain is not finished by the first sub-goal's finish`() = runTest {
        // «اینستاگرام رو باز کن، عرفان رو جستجو کن، پروفایلش رو باز کن و بهش پیام بده سلام»
        val planner = ScriptedPlanner(
            PlanResponse(speech = "انجام شد", done = true, steps = listOf(step("open_app", "app" to "Instagram"), step("finish", "summary" to "انجام شد، اینستاگرام باز شد"))),
            PlanResponse(speech = "", steps = listOf(step("tap_text", "text" to "Search"))),
            PlanResponse(speech = "", steps = listOf(step("type_text", "text" to "عرفان"))),
            PlanResponse(speech = "", steps = listOf(step("tap_text", "text" to "عرفان"))),
            PlanResponse(speech = "", steps = listOf(step("tap_text", "text" to "Message"))),
            PlanResponse(speech = "", steps = listOf(step("type_text", "text" to "سلام"), step("submit"))),
            PlanResponse(speech = "", steps = listOf(step("finish", "summary" to "انجام شد، به عرفان پیام دادم"))),
        )
        val device = SamsungMessages()
        val ui = Speech()
        val goal = "اینستاگرام رو باز کن، عرفان رو جستجو کن، پروفایلش رو باز کن و بهش پیام بده سلام"
        val result = AgentLoop(planner, device, ui).run(goal)
        assertEquals(StopReason.DONE, result.reason)
        assertEquals("انجام شد، به عرفان پیام دادم", result.speech)
        assertFalse(ui.spoken.any { it.contains("اینستاگرام باز شد") }, "early sub-goal finish was spoken: ${ui.spoken}")
        assertEquals(listOf("open_app", "tap_text", "type_text", "tap_text", "tap_text", "type_text", "submit"), device.executed)
        // the whole goal stays pinned in every step call
        planner.requests.drop(1).forEach { r -> assertTrue(r.history.any { it.content == goal }, "goal lost") }
        assertTrue(AgentLoop(planner, device, ui).let { true })
    }

    @Test fun `default budget is big enough for chains`() = runTest {
        val many = (1..30).map { PlanResponse(speech = "", steps = listOf(step("tap_text", "text" to "x$it"))) }
        val planner = ScriptedPlanner(*(many + PlanResponse(speech = "", steps = listOf(step("finish", "summary" to "تمام")))).toTypedArray())
        val r = AgentLoop(planner, SamsungMessages(), Speech()).run("زنجیره")
        assertEquals(StopReason.DONE, r.reason)
        assertEquals(31, r.iterations)
    }

    @Test fun `a screenshot travels as a fresh image once, not as text`() = runTest {
        val shot = "data:image/jpeg;base64,QUJDRA=="
        val device = object : Device by SamsungMessages() {
            override suspend fun execute(step: Step) =
                if (step.action == "screenshot") StepOutcome(step, true, data = shot) else StepOutcome(step, true)
            override suspend fun observe() = StepOutcome(Step("read_screen"), true, data = "APP: x")
        }
        val planner = ScriptedPlanner(
            PlanResponse(speech = "", steps = listOf(step("screenshot"))),
            PlanResponse(speech = "", steps = listOf(step("tap_xy", "x" to "1", "y" to "2"))),
            PlanResponse(speech = "", steps = listOf(step("finish", "summary" to "ok"))),
        )
        AgentLoop(planner, device, Speech()).run("ببین")
        assertEquals("QUJDRA==", planner.requests[1].screenImage)
        assertFalse(planner.requests[1].observation!!.data!!.contains("base64"))
        assertNull(planner.requests[2].screenImage, "an old screenshot must not be resent as the current screen")
    }
}
