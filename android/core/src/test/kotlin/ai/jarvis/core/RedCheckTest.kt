package ai.jarvis.core
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertTrue
/** Same scenario as VerificationLoopTest #1, written against the v3.2 API, to show it fails there. */
class RedCheckTest {
    @Test fun `A - false sent claim batched with actions is not spoken and the model is asked again`() = runTest {
        val claim = "انجام شد، پیام با شماره جدید ارسال شد"
        val reqs = mutableListOf<PlanRequest>()
        val planner = object : Planner { override suspend fun plan(request: PlanRequest): PlanResponse { reqs += request
            return if (reqs.size == 1) PlanResponse(speech = claim, done = true, steps = listOf(
                Step("type_text", mapOf("text" to JsonPrimitive("۰۹۳۷۳۱۱۷۸۸۸"))), Step("finish", mapOf("summary" to JsonPrimitive(claim)))))
            else PlanResponse(speech = "روی صفحه خطا هست", done = true) } }
        val spoken = mutableListOf<String>()
        val device = object : Device {
            override suspend fun execute(step: Step) = StepOutcome(step, true, data = if (step.action == "read_screen") "ALERT: Their phone number isn't valid. [0] button \"OK\" C" else null)
            override suspend fun deviceState(): JsonObject? = null
            override fun needsConfirmation(step: Step) = false
            override suspend fun confirm(step: Step) = true }
        val ui = object : Ui { override suspend fun say(text: String) { spoken += text }
            override suspend fun askUser(question: String, options: List<String>, secret: Boolean): String? = null
            override suspend fun onStep(step: Step, outcome: StepOutcome) {} }
        AgentLoop(planner, device, ui).run("شماره رو بزن")
        assertTrue(claim !in spoken, "v3.2 spoke the unverified claim: $spoken")
        assertTrue(reqs.size >= 2 && reqs[1].observation?.data?.contains("isn't valid") == true, "no fresh screen reached the model")
    }
}
