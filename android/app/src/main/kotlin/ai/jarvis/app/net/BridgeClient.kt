package ai.jarvis.app.net

import ai.jarvis.app.data.SettingsProvider
import ai.jarvis.app.data.SettingsStore
import ai.jarvis.core.JarvisJson
import ai.jarvis.core.PlanRequest
import ai.jarvis.core.PlanResponse
import ai.jarvis.core.Planner
import ai.jarvis.core.Conversant
import ai.jarvis.core.ConverseRequest
import ai.jarvis.core.ConverseResponse
import ai.jarvis.core.SttResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The only network code in the app.
 *
 * It talks to exactly two endpoints on the user's own relay:
 *   POST /api/plan    — the brain
 *   GET  /api/health  — "Test connection"
 *
 * It sends the device token as a Bearer header, plus the AI provider, key and
 * model chosen in Settings (X-AI-* headers) when the user entered them. If the server is unreachable the error is surfaced to the
 * user verbatim instead of being swallowed.
 */
class BridgeClient(private val settings: SettingsProvider) : Planner, Conversant {

    private val json: Json = JarvisJson

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    override suspend fun plan(request: PlanRequest): PlanResponse = withContext(Dispatchers.IO) {
        val snap = settings.snapshot()
        if (snap.deviceToken.isBlank()) {
            throw BridgeException("توکن دستگاه تنظیم نشده است. در تنظیمات وارد کنید.")
        }
        if (snap.serverUrl.isBlank() || snap.serverUrl.contains("your-jarvis")) {
            throw BridgeException("آدرس سرور تنظیم نشده است. در تنظیمات آدرس سرور خودتان را وارد کنید.")
        }

        val payload = json.encodeToString(PlanRequest.serializer(), request)
        val body = payload.toRequestBody(JSON)
        val httpRequest = Request.Builder()
            .url("${snap.serverUrl}/api/plan")
            .addHeader("Authorization", "Bearer ${snap.deviceToken}")
            .addHeader("Content-Type", "application/json")
            .withAiHeaders(snap)
            .post(body)
            .build()

        http.newCall(httpRequest).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw BridgeException(describeError(response.code, text))
            }
            try {
                json.decodeFromString(PlanResponse.serializer(), text)
            } catch (e: Exception) {
                throw BridgeException("پاسخ سرور قابل خواندن نبود: ${e.message}")
            }
        }
    }

    /** v3.0: one spoken turn — chat reply or a phone task (POST /api/converse). */
    override suspend fun converse(request: ConverseRequest): ConverseResponse = withContext(Dispatchers.IO) {
        val snap = checkedSnapshot()
        val body = json.encodeToString(ConverseRequest.serializer(), request).toRequestBody(JSON)
        val httpRequest = Request.Builder()
            .url("${snap.serverUrl}/api/converse")
            .addHeader("Authorization", "Bearer ${snap.deviceToken}")
            .withAiHeaders(snap)
            .post(body)
            .build()
        http.newCall(httpRequest).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw BridgeException(describeError(response.code, text))
            try {
                json.decodeFromString(ConverseResponse.serializer(), text)
            } catch (e: Exception) {
                throw BridgeException("پاسخ سرور قابل خواندن نبود: ${e.message}")
            }
        }
    }

    /**
     * v3.1: one spoken turn from recorded audio — the server transcribes
     * (Persian-first) and answers in the same call.
     */
    suspend fun converseAudio(wav: ByteArray, history: List<ai.jarvis.core.Turn>, locale: String, userName: String, sessionState: ai.jarvis.core.SessionState? = null): ConverseResponse =
        converse(
            ConverseRequest(
                utterance = "", history = history, locale = locale, userName = userName,
                audio = java.util.Base64.getEncoder().encodeToString(wav), audioMime = "audio/wav", sessionState = sessionState,
            ),
        )

    /** v3.1: transcription only (POST /api/stt). */
    suspend fun stt(wav: ByteArray): SttResponse = withContext(Dispatchers.IO) {
        val snap = checkedSnapshot()
        val payload = kotlinx.serialization.json.buildJsonObject {
            put("audio", kotlinx.serialization.json.JsonPrimitive(java.util.Base64.getEncoder().encodeToString(wav)))
            put("audioMime", kotlinx.serialization.json.JsonPrimitive("audio/wav"))
        }.toString().toRequestBody(JSON)
        val httpRequest = Request.Builder()
            .url("${snap.serverUrl}/api/stt")
            .addHeader("Authorization", "Bearer ${snap.deviceToken}")
            .withAiHeaders(snap)
            .post(payload)
            .build()
        http.newCall(httpRequest).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw BridgeException(describeError(response.code, text))
            try {
                json.decodeFromString(SttResponse.serializer(), text)
            } catch (e: Exception) {
                throw BridgeException("پاسخ سرور قابل خواندن نبود: ${e.message}")
            }
        }
    }

    /** v3.0: Persian speech from the relay (POST /api/tts) as WAV bytes. */
    suspend fun tts(text: String, voice: String, locale: String): ByteArray = withContext(Dispatchers.IO) {
        val snap = checkedSnapshot()
        val payload = kotlinx.serialization.json.buildJsonObject {
            put("text", kotlinx.serialization.json.JsonPrimitive(text))
            put("voice", kotlinx.serialization.json.JsonPrimitive(voice))
            put("locale", kotlinx.serialization.json.JsonPrimitive(locale))
        }.toString().toRequestBody(JSON)
        val httpRequest = Request.Builder()
            .url("${snap.serverUrl}/api/tts")
            .addHeader("Authorization", "Bearer ${snap.deviceToken}")
            .withAiHeaders(snap)
            .post(payload)
            .build()
        http.newCall(httpRequest).execute().use { response ->
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (!response.isSuccessful) throw BridgeException(describeError(response.code, String(bytes)))
            if (bytes.size < 44) throw BridgeException("صدای سرور خالی بود.")
            bytes
        }
    }

    private suspend fun checkedSnapshot(): SettingsStore.Snapshot {
        val snap = settings.snapshot()
        if (snap.deviceToken.isBlank()) throw BridgeException("توکن دستگاه تنظیم نشده است. در تنظیمات وارد کنید.")
        if (snap.serverUrl.isBlank() || snap.serverUrl.contains("your-jarvis")) {
            throw BridgeException("آدرس سرور تنظیم نشده است. در تنظیمات آدرس سرور خودتان را وارد کنید.")
        }
        return snap
    }

    /** "Test connection" in settings. Returns a human-readable result. */
    suspend fun health(): HealthResult = withContext(Dispatchers.IO) {
        val snap = settings.snapshot()
        if (snap.deviceToken.isBlank()) return@withContext HealthResult(false, "توکن دستگاه خالی است.")
        if (snap.serverUrl.isBlank()) return@withContext HealthResult(false, "آدرس سرور خالی است.")

        val request = Request.Builder()
            .url("${snap.serverUrl}/api/health")
            .addHeader("Authorization", "Bearer ${snap.deviceToken}")
            .withAiHeaders(snap)
            .get()
            .build()

        try {
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext HealthResult(false, describeError(response.code, text))
                }
                val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    ?: return@withContext HealthResult(false, "پاسخ سرور قابل خواندن نبود.")
                val provider = obj["provider"]?.jsonPrimitive?.content ?: "?"
                val model = obj["model"]?.jsonPrimitive?.content ?: "?"
                val keyOk = obj["key_configured"]?.jsonPrimitive?.content == "true"
                if (!keyOk) {
                    return@withContext HealthResult(false, "سرور در دسترس است اما کلید مدل نه در برنامه وارد شده نه روی سرور.")
                }
                val source = when (obj["key_source"]?.jsonPrimitive?.content) {
                    "app" -> "کلید از برنامه"
                    "server" -> "کلید روی سرور"
                    else -> ""
                }
                HealthResult(true, "متصل است — $provider / $model $source".trim())
            }
        } catch (e: IOException) {
            HealthResult(false, "اتصال برقرار نشد: ${e.message}")
        }
    }

    private fun describeError(code: Int, body: String): String {
        val serverMessage = runCatching {
            json.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.content
        }.getOrNull()

        return when (code) {
            401 -> "توکن دستگاه پذیرفته نشد (۴۰۱). توکن را در تنظیمات بررسی کنید."
            429 -> "تعداد درخواست‌ها زیاد است (۴۲۹). کمی صبر کنید."
            500 -> serverMessage ?: "سرور تنظیم نشده است (۵۰۰)."
            502, 504 -> serverMessage ?: "مدل پاسخ نداد ($code)."
            else -> serverMessage ?: "خطای سرور ($code)."
        }
    }

    /** Adds the provider/key/model chosen in Settings; blank values are skipped so the server's env is used. */
    private fun Request.Builder.withAiHeaders(snap: SettingsStore.Snapshot): Request.Builder {
        if (snap.aiProvider.isNotBlank()) addHeader("X-AI-Provider", snap.aiProvider)
        if (snap.aiKey.isNotBlank()) addHeader("X-AI-Key", snap.aiKey)
        if (snap.aiModel.isNotBlank()) addHeader("X-AI-Model", snap.aiModel)
        return this
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

class BridgeException(message: String) : Exception(message)

data class HealthResult(val ok: Boolean, val message: String)

/** Small helper so callers can build a device-state object without ceremony. */
fun deviceStateJson(map: Map<String, String>): JsonObject =
    JsonObject(map.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) })
