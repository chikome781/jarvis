package ai.jarvis.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "jarvis_settings")

/**
 * Settings, persisted with DataStore.
 *
 * The device token proves to the relay that this phone may talk to it.
 * The optional AI key (entered in Settings) is stored only as Keystore
 * ciphertext and sent to the user's own relay over HTTPS per request; the
 * relay uses it for that call and never stores or logs it. It is excluded from cloud backup (see
 * data_extraction_rules.xml) so it does not leak through a Google account.
 */
class SettingsStore(private val context: Context) : SettingsProvider {

    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val DEVICE_TOKEN = stringPreferencesKey("device_token")
        val LOCALE = stringPreferencesKey("locale")
        val SPEAK_REPLIES = booleanPreferencesKey("speak_replies")
        val CONFIRM_RISKY = booleanPreferencesKey("confirm_risky")
        val AUTO_LISTEN = booleanPreferencesKey("auto_listen")
        val MIGRATED_33 = booleanPreferencesKey("migrated_33")
        val MAX_ITERATIONS = intPreferencesKey("max_iterations")
        val WAKE_WORD = booleanPreferencesKey("wake_word")
        val ONBOARDED = booleanPreferencesKey("onboarded")
        val AI_PROVIDER = stringPreferencesKey("ai_provider")
        val AI_KEY_ENC = stringPreferencesKey("ai_key_enc")
        val AI_MODEL = stringPreferencesKey("ai_model")
        val VOICE_MODE = stringPreferencesKey("voice_mode")
        val TTS_VOICE = stringPreferencesKey("tts_voice")
        val WAKE_THRESHOLD = floatPreferencesKey("wake_threshold")
        val USER_NAME = stringPreferencesKey("user_name")
        val STOP_LISTEN = booleanPreferencesKey("stop_listen_during_task")
        val BARGE_IN = booleanPreferencesKey("barge_in_enabled")
        // v3.1
        val MIGRATED_31 = booleanPreferencesKey("migrated_31")
        val WAKE_SCREEN_ONLY = booleanPreferencesKey("wake_screen_on_only")
        val WAKE_CHARGING_ONLY = booleanPreferencesKey("wake_charging_only")
        val WAKE_PROFILE = stringPreferencesKey("wake_profile")
        val STT_ENGINE = stringPreferencesKey("stt_engine")
        val ASSIST_SETUP_SEEN = booleanPreferencesKey("assist_setup_seen")
    }

    val serverUrl: Flow<String> = context.dataStore.data.map {
        if (LOCKED_SERVER.isNotBlank()) LOCKED_SERVER
        else (it[Keys.SERVER_URL]?.takeIf { s -> s.isNotBlank() && !s.contains("your-jarvis") } ?: DEFAULT_SERVER)
    }
    val deviceToken: Flow<String> = context.dataStore.data.map {
        if (LOCKED_TOKEN.isNotBlank()) LOCKED_TOKEN
        else (it[Keys.DEVICE_TOKEN]?.takeIf { t -> t.isNotBlank() } ?: "")
    }
    val locale: Flow<String> = context.dataStore.data.map { it[Keys.LOCALE] ?: "fa-IR" }
    val speakReplies: Flow<Boolean> = context.dataStore.data.map { it[Keys.SPEAK_REPLIES] ?: true }
    val confirmRisky: Flow<Boolean> = context.dataStore.data.map { it[Keys.CONFIRM_RISKY] ?: true }
    val autoListen: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTO_LISTEN] ?: false }
    val maxIterations: Flow<Int> = context.dataStore.data.map { it[Keys.MAX_ITERATIONS] ?: 40 }
    /** v3.1: OFF by default — the default-assistant gesture is the main way in. */
    val wakeWord: Flow<Boolean> = context.dataStore.data.map { it[Keys.WAKE_WORD] ?: false }
    val wakeScreenOnly: Flow<Boolean> = context.dataStore.data.map { it[Keys.WAKE_SCREEN_ONLY] ?: false }
    val wakeChargingOnly: Flow<Boolean> = context.dataStore.data.map { it[Keys.WAKE_CHARGING_ONLY] ?: false }
    /** Serialized personal "Hey Jarvis" profile from enrollment (WakeProfile), "" = none. */
    val wakeProfile: Flow<String> = context.dataStore.data.map { it[Keys.WAKE_PROFILE] ?: "" }
    /** "server" (record in-app, Gemini transcribes; default) or "android" (system recognizer, fa-IR forced). */
    val sttEngine: Flow<String> = context.dataStore.data.map { it[Keys.STT_ENGINE] ?: "server" }
    val assistSetupSeen: Flow<Boolean> = context.dataStore.data.map { it[Keys.ASSIST_SETUP_SEEN] ?: false }
    val onboarded: Flow<Boolean> = context.dataStore.data.map { it[Keys.ONBOARDED] ?: false }
    val aiProvider: Flow<String> = context.dataStore.data.map { it[Keys.AI_PROVIDER] ?: "gemini" }
    val aiModel: Flow<String> = context.dataStore.data.map { it[Keys.AI_MODEL] ?: "" }
    /** v3.0 voice mode: "auto" (Android TTS if a Persian voice exists, else server), "android", "server". */
    val voiceMode: Flow<String> = context.dataStore.data.map { it[Keys.VOICE_MODE] ?: "auto" }
    /** Gemini TTS voice used by the server fallback. */
    val ttsVoice: Flow<String> = context.dataStore.data.map { it[Keys.TTS_VOICE] ?: "Charon" }
    /** openWakeWord score threshold; lower = more sensitive (more false wakes). */
    val wakeThreshold: Flow<Float> = context.dataStore.data.map { it[Keys.WAKE_THRESHOLD] ?: 0.5f }
    val userName: Flow<String> = context.dataStore.data.map { it[Keys.USER_NAME] ?: "عرفان" }
    /** Listen for «بسه / وایسا» while a task runs (costs recognizer beeps on some phones). */
    val stopListen: Flow<Boolean> = context.dataStore.data.map { it[Keys.STOP_LISTEN] ?: true }
    val bargeInEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.BARGE_IN] ?: true }

    /** Decrypted on read; empty when the user relies on the server's own key. */
    val aiKey: Flow<String> = context.dataStore.data.map { KeyVault.decrypt(it[Keys.AI_KEY_ENC] ?: "") }

    suspend fun ensureDefaults() {
        context.dataStore.edit { prefs ->
            prefs[Keys.SERVER_URL] = DEFAULT_SERVER
            if (LOCKED_TOKEN.isNotBlank()) prefs[Keys.DEVICE_TOKEN] = LOCKED_TOKEN
            if (prefs[Keys.LOCALE].isNullOrBlank()) prefs[Keys.LOCALE] = "fa-IR"
            // v3.1 migration: the always-on mic (green dot) is now opt-in.
            if (prefs[Keys.MIGRATED_31] != true) {
                prefs[Keys.WAKE_WORD] = false
                prefs[Keys.MIGRATED_31] = true
            }
            // v3.3: one command per mic tap / wake word is the default again;
            // continuous conversation is opt-in. Older chains of 20 s re-listening
            // ended here; a stale auto_listen value is reset once. Chains need
            // room: an old small step budget is raised to the new floor once.
            if (prefs[Keys.MIGRATED_33] != true) {
                prefs[Keys.AUTO_LISTEN] = false
                val it0 = prefs[Keys.MAX_ITERATIONS]
                if (it0 != null && it0 < 40) prefs[Keys.MAX_ITERATIONS] = 40
                prefs[Keys.MIGRATED_33] = true
            }
        }
    }

    suspend fun setServerUrl(value: String) = context.dataStore.edit {
        it[Keys.SERVER_URL] = value.trim().trimEnd('/')
    }

    suspend fun setDeviceToken(value: String) = context.dataStore.edit {
        it[Keys.DEVICE_TOKEN] = value.trim()
    }

    suspend fun setLocale(value: String) = context.dataStore.edit { it[Keys.LOCALE] = value }
    suspend fun setSpeakReplies(value: Boolean) = context.dataStore.edit { it[Keys.SPEAK_REPLIES] = value }
    suspend fun setConfirmRisky(value: Boolean) = context.dataStore.edit { it[Keys.CONFIRM_RISKY] = value }
    suspend fun setAutoListen(value: Boolean) = context.dataStore.edit { it[Keys.AUTO_LISTEN] = value }
    suspend fun setMaxIterations(value: Int) = context.dataStore.edit {
        it[Keys.MAX_ITERATIONS] = value.coerceIn(1, 100)
    }
    suspend fun setWakeWord(value: Boolean) = context.dataStore.edit { it[Keys.WAKE_WORD] = value }
    suspend fun setOnboarded(value: Boolean) = context.dataStore.edit { it[Keys.ONBOARDED] = value }
    suspend fun setAiProvider(value: String) = context.dataStore.edit { it[Keys.AI_PROVIDER] = value.trim().lowercase() }
    suspend fun setAiModel(value: String) = context.dataStore.edit { it[Keys.AI_MODEL] = value.trim() }
    suspend fun setVoiceMode(value: String) = context.dataStore.edit { it[Keys.VOICE_MODE] = value }
    suspend fun setTtsVoice(value: String) = context.dataStore.edit { it[Keys.TTS_VOICE] = value }
    suspend fun setWakeThreshold(value: Float) = context.dataStore.edit { it[Keys.WAKE_THRESHOLD] = value.coerceIn(0.2f, 0.9f) }
    suspend fun setUserName(value: String) = context.dataStore.edit { it[Keys.USER_NAME] = value.trim().ifBlank { "عرفان" } }
    suspend fun setStopListen(value: Boolean) = context.dataStore.edit { it[Keys.STOP_LISTEN] = value }
    suspend fun setBargeInEnabled(value: Boolean) = context.dataStore.edit { it[Keys.BARGE_IN] = value }
    suspend fun setWakeScreenOnly(value: Boolean) = context.dataStore.edit { it[Keys.WAKE_SCREEN_ONLY] = value }
    suspend fun setWakeChargingOnly(value: Boolean) = context.dataStore.edit { it[Keys.WAKE_CHARGING_ONLY] = value }
    suspend fun setWakeProfile(value: String) = context.dataStore.edit { it[Keys.WAKE_PROFILE] = value }
    suspend fun setSttEngine(value: String) = context.dataStore.edit { it[Keys.STT_ENGINE] = value }
    suspend fun setAssistSetupSeen(value: Boolean) = context.dataStore.edit { it[Keys.ASSIST_SETUP_SEEN] = value }
    suspend fun setAiKey(value: String) = context.dataStore.edit { it[Keys.AI_KEY_ENC] = KeyVault.encrypt(value.trim()) }

    override suspend fun snapshot(): Snapshot = Snapshot(
        serverUrl = serverUrl.first(),
        deviceToken = deviceToken.first(),
        locale = locale.first(),
        speakReplies = speakReplies.first(),
        confirmRisky = confirmRisky.first(),
        autoListen = autoListen.first(),
        maxIterations = maxIterations.first(),
        wakeWord = wakeWord.first(),
        aiProvider = aiProvider.first(),
        aiKey = aiKey.first(),
        aiModel = aiModel.first(),
        voiceMode = voiceMode.first(),
        ttsVoice = ttsVoice.first(),
        wakeThreshold = wakeThreshold.first(),
        userName = userName.first(),
        stopListen = stopListen.first(),
        bargeInEnabled = bargeInEnabled.first(),
        wakeScreenOnly = wakeScreenOnly.first(),
        wakeChargingOnly = wakeChargingOnly.first(),
        wakeProfile = wakeProfile.first(),
        sttEngine = sttEngine.first(),
    )

    data class Snapshot(
        val serverUrl: String,
        val deviceToken: String,
        val locale: String,
        val speakReplies: Boolean,
        val confirmRisky: Boolean,
        val autoListen: Boolean,
        val maxIterations: Int,
        val wakeWord: Boolean,
        val aiProvider: String = "gemini",
        val aiKey: String = "",
        val aiModel: String = "",
        val voiceMode: String = "auto",
        val ttsVoice: String = "Charon",
        val wakeThreshold: Float = 0.5f,
        val userName: String = "عرفان",
        val stopListen: Boolean = true,
        val bargeInEnabled: Boolean = true,
        val wakeScreenOnly: Boolean = false,
        val wakeChargingOnly: Boolean = false,
        val wakeProfile: String = "",
        val sttEngine: String = "server",
    )

    companion object {
        val LOCKED_SERVER: String =
            ai.jarvis.app.BuildConfig.DEFAULT_SERVER_URL.trim().trimEnd('/')
        val LOCKED_TOKEN: String =
            ai.jarvis.app.BuildConfig.DEFAULT_DEVICE_TOKEN.trim()
        val hasLockedServer: Boolean get() = LOCKED_SERVER.isNotBlank()
        val hasLockedToken: Boolean get() = LOCKED_TOKEN.isNotBlank()

        /** Pre-configured relay URL baked into the build. */
        val DEFAULT_SERVER: String =
            LOCKED_SERVER.ifBlank { "https://jarvis-relay-azure.vercel.app" }
    }
}
