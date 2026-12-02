package ai.jarvis.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** v3.2: task memory (history notes) and repeated-failure protection. */
class TaskMemoryTest {

    private fun step(action: String, vararg params: Pair<String, String>) =
        Step(action, params.associate { it.first to JsonPrimitive(it.second) })

    private class ScriptedPlanner(private val responses: MutableList<PlanResponse>) : Planner {
        val requests = mutableListOf<PlanRequest>()
        override suspend fun plan(request: PlanRequest): PlanResponse {
            requests += request
            return if (responses.isEmpty()) PlanResponse(speech = "تمام", done = true) else responses.removeAt(0)
        }
    }

    private class Dev(val fn: (Step) -> StepOutcome) : Device {
        val executed = mutableListOf<Step>()
        override suspend fun execute(step: Step): StepOutcome { executed += step; return fn(step) }
        override suspend fun observe(): StepOutcome = StepOutcome(Step("read_screen"), true, data = "APP: x")
        override suspend fun deviceState(): JsonObject = JsonObject(emptyMap())
        override fun needsConfirmation(step: Step) = false
        override suspend fun confirm(step: Step) = true
    }

    private class QuietUi : Ui {
        override suspend fun say(text: String) {}
        override suspend fun askUser(question: String, options: List<String>, secret: Boolean): String? = null
        override suspend fun onStep(step: Step, outcome: StepOutcome) {}
    }

    private val noEffect = "scroll had no effect (end of list or not scrollable)"

    // ------------------------------------------------------------ TaskNote

    @Test
    fun `note folds repeats and names failures`() {
        val outs = listOf(
            StepOutcome(step("open_app", "app" to "Settings"), true),
            StepOutcome(step("scroll", "direction" to "down"), false, error = noEffect),
            StepOutcome(step("scroll", "direction" to "down"), false, error = noEffect),
            StepOutcome(step("scroll", "direction" to "down"), false, error = noEffect),
        )
        val note = TaskNote.format("تنظیمات رو باز کن و برو پایین", outs, null)
        assertEquals(
            "[task: تنظیمات رو باز کن و برو پایین] steps: open_app(Settings) ok; scroll(down) FAILED (no effect) x3; [ABANDONED] stopped by user",
            note,
        )
    }

    @Test
    fun `note stays under the cap and keeps first and last steps`() {
        val outs = (1..60).map { StepOutcome(step("tap_text", "text" to "item number $it"), it % 2 == 0, error = "element_not_found") }
        val note = TaskNote.format("g".repeat(200), outs, StopReason.MAX_ITERATIONS)
        assertTrue(note.length <= TaskNote.MAX_NOTE_CHARS, "length ${note.length}")
        assertTrue(note.contains("tap_text(item number 1)"))
        assertTrue(note.contains("…"))
        assertTrue(note.endsWith("step limit reached"))
        assertTrue(note.length < 2000) // server per-message cap
    }

    @Test
    fun `note with no steps and each ending`() {
        assertEquals("[task: x] steps: none; done", TaskNote.format("x", emptyList(), StopReason.DONE))
        assertTrue(TaskNote.format("x", emptyList(), StopReason.NEEDS_USER, pausedForUser = true).endsWith("handed to user"))
        assertTrue(TaskNote.format("x", emptyList(), StopReason.FAILED).endsWith("failed"))
    }

    // ---------------------------------------------------------- AgentLoop

    @Test
    fun `same step with no effect three times in a row stops with a Persian message`() = runTest {
        val responses = MutableList(10) {
            PlanResponse(speech = "", steps = listOf(step("scroll", "direction" to "down")))
        }
        val planner = ScriptedPlanner(responses)
        val dev = Dev { StepOutcome(Step("scroll"), false, error = noEffect, data = noEffect) }
        val loop = AgentLoop(planner, dev, QuietUi(), maxIterations = 40)

        val result = loop.run("برو پایین")

        assertEquals(StopReason.FAILED, result.reason)
        assertEquals(3, dev.executed.size)
        assertTrue(result.speech.contains("اسکرول به پایین"), result.speech)
        assertTrue(result.speech.contains("متوقف"))
        // outcomes keep the real params, not the executor's placeholder step
        assertEquals("down", result.outcomes.first().step.str("direction"))
        assertTrue(TaskNote.format("برو پایین", result).contains("scroll(down) FAILED (no effect) x3; failed"))
    }

    @Test
    fun `read_screen between failures does not reset the streak, a real success does`() = runTest {
        val planner = ScriptedPlanner(mutableListOf(
            PlanResponse(steps = listOf(step("read_screen"), step("scroll", "direction" to "down"))),
            PlanResponse(steps = listOf(step("read_screen"), step("scroll", "direction" to "down"))),
            PlanResponse(steps = listOf(step("tap_text", "text" to "Wi-Fi"))),
            PlanResponse(steps = listOf(step("scroll", "direction" to "down"))),
            PlanResponse(steps = listOf(step("scroll", "direction" to "down"))),
            PlanResponse(speech = "تمام", done = true),
        ))
        val dev = Dev { s ->
            if (s.action == "scroll") StepOutcome(s, false, error = noEffect) else StepOutcome(s, true, data = "ok")
        }
        val result = AgentLoop(planner, dev, QuietUi(), maxIterations = 40).run("x")
        // 2 failures, success (tap), 2 failures → never 3 in a row
        assertEquals(StopReason.DONE, result.reason)

        val planner2 = ScriptedPlanner(MutableList(6) {
            PlanResponse(steps = listOf(step("read_screen"), step("scroll", "direction" to "down")))
        })
        val r2 = AgentLoop(planner2, dev, QuietUi(), maxIterations = 40).run("x")
        assertEquals(StopReason.FAILED, r2.reason)
    }

    @Test
    fun `a different direction is a different step`() = runTest {
        val dirs = listOf("down", "down", "up", "down", "down")
        val planner = ScriptedPlanner(dirs.map { PlanResponse(steps = listOf(step("scroll", "direction" to it))) }.toMutableList())
        val dev = Dev { s -> StepOutcome(s, false, error = noEffect) }
        val result = AgentLoop(planner, dev, QuietUi(), maxIterations = 40).run("x")
        assertEquals(StopReason.DONE, result.reason)
        assertEquals(5, dev.executed.size)
    }

    @Test
    fun `each plan request carries earlier steps and failures in history`() = runTest {
        val planner = ScriptedPlanner(mutableListOf(
            PlanResponse(speech = "باز می‌کنم", steps = listOf(step("open_app", "app" to "Settings"), step("scroll", "direction" to "down"))),
            PlanResponse(steps = listOf(step("read_screen"))),
            PlanResponse(speech = "تمام", done = true),
        ))
        val dev = Dev { s ->
            if (s.action == "scroll") StepOutcome(Step("scroll"), false, error = noEffect, data = noEffect)
            else StepOutcome(s, true)
        }
        AgentLoop(planner, dev, QuietUi()).run("برو پایین")

        val second = planner.requests[1]
        assertEquals(false, second.observation?.ok)
        assertEquals(noEffect, second.observation?.error)
        val trace = second.history.last { it.role == "assistant" }.content
        assertTrue(trace.startsWith("[device]"), trace)
        assertTrue(trace.contains("open_app(Settings): ok"), trace)
        assertTrue(trace.contains("scroll(down): FAILED — $noEffect"), trace)
        assertTrue(second.history.all { it.role == "user" || it.role == "assistant" })
        assertTrue(second.history.all { it.content.length <= 2000 })
    }

    @Test
    fun `goal stays in the plan history on long runs`() = runTest {
        val planner = ScriptedPlanner(MutableList(15) { i ->
            PlanResponse(speech = "مرحله $i", steps = listOf(step("tap_text", "text" to "b$i")))
        })
        val dev = Dev { s -> StepOutcome(s, true) }
        AgentLoop(planner, dev, QuietUi(), maxIterations = 15).run("هدف اصلی", history = listOf(Turn("user", "قبلی")))
        val last = planner.requests.last()
        assertEquals(12, last.history.size)
        assertEquals(Turn("user", "هدف اصلی"), last.history.first())
    }

    @Test
    fun `step log survives cancellation`() = runTest {
        val planner = ScriptedPlanner(mutableListOf(
            PlanResponse(steps = listOf(step("open_app", "app" to "Settings"), step("scroll", "direction" to "down"))),
        ))
        val dev = Dev { s -> if (s.action == "scroll") throw CancellationException("stop") else StepOutcome(s, true) }
        val loop = AgentLoop(planner, dev, QuietUi())
        assertFailsWith<CancellationException> { loop.run("x") }
        val note = TaskNote.format("x", loop.stepLog, null)
        assertEquals("[task: x] steps: open_app(Settings) ok; [ABANDONED] stopped by user", note)
    }
}
