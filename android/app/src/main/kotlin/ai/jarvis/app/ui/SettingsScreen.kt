package ai.jarvis.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.jarvis.app.JarvisApp
import ai.jarvis.app.R
import ai.jarvis.app.conversation.VoiceAssistantService
import kotlinx.coroutines.launch

/**
 * v3.1 Settings: a short grouped list; every group opens its own page, so the
 * main list stays calm. Values save the moment they change (no Save button),
 * except the server fields in Advanced.
 */
@Composable
fun SettingsScreen(startPage: String, onBack: () -> Unit, onRequestPermissions: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(startPage) }
    val back = { if (page == "home" || page == startPage && startPage != "home") onBack() else page = if (page == "enroll") "voice" else "home" }
    BackHandler(onBack = back)
    when (page) {
        "assistant" -> AssistantPage(back)
        "voice" -> VoicePage(back, openEnroll = { page = "enroll" })
        "enroll" -> EnrollScreen(onDone = { page = "voice" })
        "setup" -> SetupPage(back, onRequestPermissions)
        "advanced" -> AdvancedPage(back)
        else -> HomePage(onBack, open = { page = it })
    }
}

// ------------------------------------------------------------------ scaffolding

@Composable
fun PageScaffold(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            HorizontalDivider(thickness = 0.5.dp, color = cs.outlineVariant)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = {
                    Spacer(Modifier.height(4.dp))
                    content()
                    Spacer(Modifier.height(24.dp))
                    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                },
            )
        }
    }
}

@Composable
fun Section(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp, bottom = 2.dp, start = 2.dp),
    )
}

@Composable
fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun NavRow(title: String, subtitle: String? = null, badge: Int = 0, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        color = cs.surface,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, cs.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
            }
            if (badge > 0) Badge(containerColor = cs.tertiary) { Text("$badge") }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = cs.onSurfaceVariant)
        }
    }
}

@Composable
fun SwitchRow(title: String, subtitle: String? = null, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun StatusRow(title: String, ok: Boolean, detail: String? = null, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Outlined.ErrorOutline, null,
            tint = if (ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (!ok) TextButton(onClick = onClick) { Text(action, fontSize = 13.sp) }
    }
}

// ------------------------------------------------------------------------ home

@Composable
private fun HomePage(onBack: () -> Unit, open: (String) -> Unit) {
    val setup by SetupStatus.state.collectAsStateWithLifecycle()
    var langDialog by remember { mutableStateOf(false) }
    PageScaffold(stringResource(R.string.settings), onBack) {
        Section(stringResource(R.string.sec_assistant))
        NavRow(
            stringResource(R.string.assistant_page),
            if (setup.defaultAssistant) stringResource(R.string.assistant_is_default) else stringResource(R.string.assistant_not_default),
        ) { open("assistant") }
        NavRow(stringResource(R.string.voice_page), stringResource(R.string.voice_page_sub)) { open("voice") }
        Section(stringResource(R.string.sec_permissions))
        NavRow(
            stringResource(R.string.setup_page),
            if (setup.missing == 0) stringResource(R.string.setup_all_ok) else stringResource(R.string.setup_missing, setup.missing),
            badge = setup.missing,
        ) { open("setup") }
        Section(stringResource(R.string.sec_language))
        NavRow(stringResource(R.string.language), if (UiLang.isFa()) "فارسی" else "English") { langDialog = true }
        Section(stringResource(R.string.sec_advanced))
        NavRow(stringResource(R.string.advanced_page), stringResource(R.string.advanced_page_sub)) { open("advanced") }
        Spacer(Modifier.height(16.dp))
        Note("Jarvis ${ai.jarvis.app.BuildConfig.VERSION_NAME}")
    }
    if (langDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { langDialog = false },
            title = { Text(stringResource(R.string.language)) },
            text = {
                Column {
                    listOf(UiLang.EN to "English", UiLang.FA to "فارسی").forEach { (tag, label) ->
                        Row(
                            Modifier.fillMaxWidth().clickable { langDialog = false; UiLang.set(tag) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = UiLang.current() == tag, onClick = { langDialog = false; UiLang.set(tag) })
                            Text(label)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Note(stringResource(R.string.language_note))
                }
            },
            confirmButton = {},
        )
    }
}

// ------------------------------------------------------------------- assistant

@Composable
private fun AssistantPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val s = app.settings
    val scope = rememberCoroutineScope()
    val setup by SetupStatus.state.collectAsStateWithLifecycle()
    val userName by s.userName.collectAsState(initial = "")
    val confirm by s.confirmRisky.collectAsState(initial = true)
    val maxIt by s.maxIterations.collectAsState(initial = 40)
    var name by remember(userName) { mutableStateOf(userName) }

    PageScaffold(stringResource(R.string.assistant_page), onBack) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (setup.defaultAssistant) Icons.Filled.CheckCircle else Icons.Outlined.ErrorOutline, null,
                        tint = if (setup.defaultAssistant) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (setup.defaultAssistant) stringResource(R.string.assistant_is_default) else stringResource(R.string.assistant_make_default),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                Note(stringResource(R.string.assistant_explain))
                Button(onClick = { SetupStatus.openAssistantSettings(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.assistant_open_settings))
                }
            }
        }
        Section(stringResource(R.string.samsung_side_key))
        listOf(R.string.side_step_1, R.string.side_step_2, R.string.side_step_3, R.string.side_step_4).forEachIndexed { i, id ->
            Text("${i + 1}. ${stringResource(id)}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 2.dp))
        }
        OutlinedButton(onClick = { SetupStatus.openSideKeySettings(context) }, modifier = Modifier.padding(top = 4.dp)) {
            Text(stringResource(R.string.open_side_key))
        }
        Note(stringResource(R.string.side_key_other))

        Section(stringResource(R.string.sec_behaviour))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it; scope.launch { s.setUserName(it) } },
            label = { Text(stringResource(R.string.your_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        SwitchRow(stringResource(R.string.confirm_risky), stringResource(R.string.confirm_risky_sub), confirm) {
            scope.launch { s.setConfirmRisky(it) }
        }
        Text(stringResource(R.string.max_steps, maxIt), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        Slider(value = maxIt.toFloat(), onValueChange = { v -> scope.launch { s.setMaxIterations(v.toInt()) } }, valueRange = 5f..100f, steps = 18)
    }
}

// ----------------------------------------------------------------------- voice

@Composable
private fun VoicePage(onBack: () -> Unit, openEnroll: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val s = app.settings
    val scope = rememberCoroutineScope()
    val stt by s.sttEngine.collectAsState(initial = "server")
    val voiceMode by s.voiceMode.collectAsState(initial = "auto")
    val ttsVoice by s.ttsVoice.collectAsState(initial = "Charon")
    val wake by s.wakeWord.collectAsState(initial = false)
    val thr by s.wakeThreshold.collectAsState(initial = 0.5f)
    val screenOnly by s.wakeScreenOnly.collectAsState(initial = false)
    val charging by s.wakeChargingOnly.collectAsState(initial = false)
    val profile by s.wakeProfile.collectAsState(initial = "")
    val stopListen by s.stopListen.collectAsState(initial = true)
    val bargeIn by s.bargeInEnabled.collectAsState(initial = true)
    val continuous by s.autoListen.collectAsState(initial = false)
    val speak by s.speakReplies.collectAsState(initial = true)

    fun rearm() = scope.launch {
        if (s.snapshot().wakeWord) VoiceAssistantService.arm(context) else VoiceAssistantService.shutdown(context)
    }

    PageScaffold(stringResource(R.string.voice_page), onBack) {
        Section(stringResource(R.string.speech_recognition))
        listOf("server" to R.string.stt_server, "android" to R.string.stt_android).forEach { (id, label) ->
            Row(
                Modifier.fillMaxWidth().clickable { scope.launch { s.setSttEngine(id) } }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = stt == id, onClick = { scope.launch { s.setSttEngine(id) } })
                Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
            }
        }
        Note(stringResource(R.string.stt_note))

        Section(stringResource(R.string.voice_output))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("auto" to R.string.tts_auto, "server" to R.string.tts_server, "android" to R.string.tts_android).forEach { (id, label) ->
                FilterChip(selected = voiceMode == id, onClick = { scope.launch { s.setVoiceMode(id) } }, label = { Text(stringResource(label)) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Charon", "Puck", "Kore", "Aoede").forEach { v ->
                FilterChip(selected = ttsVoice == v, onClick = { scope.launch { s.setTtsVoice(v) } }, label = { Text(v) })
            }
        }
        TextButton(onClick = {
            scope.launch {
                val sp = ai.jarvis.app.voice.Speaker(context.applicationContext, app.bridge)
                val snap = s.snapshot()
                sp.speak("سلام ${snap.userName}! من جارویس هستم.", snap)
                sp.shutdown()
            }
        }) { Text(stringResource(R.string.test_voice)) }
        SwitchRow(stringResource(R.string.speak_typed), null, speak) { scope.launch { s.setSpeakReplies(it) } }

        Section(stringResource(R.string.wake_section))
        SwitchRow(stringResource(R.string.wake_title), stringResource(R.string.wake_sub), wake) { on ->
            scope.launch { s.setWakeWord(on); rearm() }
        }
        if (wake) {
            Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.wake_mic_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }
            NavRow(
                stringResource(R.string.voice_training),
                if (profile.isNotBlank()) stringResource(R.string.voice_training_done) else stringResource(R.string.voice_training_todo),
                onClick = openEnroll,
            )
            SwitchRow(stringResource(R.string.wake_screen_only), null, screenOnly) { scope.launch { s.setWakeScreenOnly(it); rearm() } }
            SwitchRow(stringResource(R.string.wake_charging_only), null, charging) { scope.launch { s.setWakeChargingOnly(it); rearm() } }
            Text(stringResource(R.string.sensitivity, "%.2f".format(thr)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            Slider(value = thr, onValueChange = { v -> scope.launch { s.setWakeThreshold(v) } }, onValueChangeFinished = { rearm() }, valueRange = 0.2f..0.9f)
            Note(stringResource(R.string.sensitivity_note))
        }

        Section(stringResource(R.string.during_tasks))
        SwitchRow(stringResource(R.string.barge_in), stringResource(R.string.barge_in_sub), bargeIn) { scope.launch { s.setBargeInEnabled(it) } }
        SwitchRow(stringResource(R.string.stop_listen), stringResource(R.string.stop_listen_sub), stopListen) { scope.launch { s.setStopListen(it) } }
        SwitchRow(stringResource(R.string.continuous_listen), stringResource(R.string.continuous_listen_sub), continuous) { scope.launch { s.setAutoListen(it) } }
    }
}

// ----------------------------------------------------------------------- setup

@Composable
@SuppressLint("BatteryLife")
private fun SetupPage(onBack: () -> Unit, onRequestPermissions: () -> Unit) {
    val context = LocalContext.current
    val st by SetupStatus.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { SetupStatus.refresh(context) }
    PageScaffold(stringResource(R.string.setup_page), onBack) {
        Section(stringResource(R.string.setup_required))
        StatusRow(
            stringResource(R.string.perm_accessibility),
            st.accessibility == SetupStatus.Access.ON,
            when (st.accessibility) {
                SetupStatus.Access.ON -> stringResource(R.string.perm_on)
                SetupStatus.Access.ENABLED_NOT_RUNNING -> stringResource(R.string.acc_enabled_not_running)
                SetupStatus.Access.OFF -> stringResource(R.string.acc_off_detail)
            },
            stringResource(R.string.open),
        ) { SetupStatus.openAccessibility(context) }
        if (st.accessibility != SetupStatus.Access.ON) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Note(stringResource(R.string.acc_restricted_help))
                    if (st.accessibility == SetupStatus.Access.ENABLED_NOT_RUNNING) Note(stringResource(R.string.acc_killed_help))
                    TextButton(onClick = { SetupStatus.openAppDetails(context) }) { Text(stringResource(R.string.open_app_info)) }
                }
            }
        }
        StatusRow(stringResource(R.string.perm_mic), st.mic, null, stringResource(R.string.allow), onRequestPermissions)
        Section(stringResource(R.string.setup_recommended))
        StatusRow(stringResource(R.string.perm_default_assistant), st.defaultAssistant, stringResource(R.string.perm_default_assistant_sub), stringResource(R.string.open)) {
            SetupStatus.openAssistantSettings(context)
        }
        StatusRow(stringResource(R.string.perm_notifications), st.notifications, null, stringResource(R.string.allow), onRequestPermissions)
        StatusRow(stringResource(R.string.perm_phone_sms), st.phoneSms, null, stringResource(R.string.allow), onRequestPermissions)
        StatusRow(stringResource(R.string.perm_contacts), st.contacts, null, stringResource(R.string.allow), onRequestPermissions)
        StatusRow(stringResource(R.string.perm_battery), st.battery, stringResource(R.string.perm_battery_sub), stringResource(R.string.open)) {
            SetupStatus.openSpecial(context, Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        }
        Section(stringResource(R.string.setup_optional))
        StatusRow(stringResource(R.string.perm_overlay), st.overlay, stringResource(R.string.perm_overlay_sub), stringResource(R.string.open)) {
            SetupStatus.openSpecial(context, Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
        }
        StatusRow(stringResource(R.string.perm_files), st.allFiles, null, stringResource(R.string.open)) {
            SetupStatus.openSpecial(context, Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
        }
        StatusRow(stringResource(R.string.perm_write_settings), st.writeSettings, null, stringResource(R.string.open)) {
            SetupStatus.openSpecial(context, Settings.ACTION_MANAGE_WRITE_SETTINGS)
        }
        StatusRow(stringResource(R.string.perm_dnd), st.dnd, null, stringResource(R.string.open)) {
            SetupStatus.openSpecial(context, Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        }
        StatusRow(stringResource(R.string.perm_install), st.installApps, null, stringResource(R.string.open)) {
            SetupStatus.openSpecial(context, Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
        }
    }
}

// -------------------------------------------------------------------- advanced

@Composable
private fun AdvancedPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val s = app.settings
    val scope = rememberCoroutineScope()
    val tokenLocked = ai.jarvis.app.data.SettingsStore.hasLockedToken
    var token by remember { mutableStateOf("") }
    var provider by remember { mutableStateOf("gemini") }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val snap = s.snapshot()
        token = snap.deviceToken; provider = snap.aiProvider; key = snap.aiKey; model = snap.aiModel
    }
    PageScaffold(stringResource(R.string.advanced_page), onBack) {
        if (!tokenLocked) {
            Section(stringResource(R.string.server))
            OutlinedTextField(
                token, { token = it }, label = { Text(stringResource(R.string.device_token)) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
        }
        Section(stringResource(R.string.ai_brain))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("gemini" to "Gemini", "openai" to "OpenAI", "openrouter" to "OpenRouter").forEach { (id, label) ->
                FilterChip(selected = provider == id, onClick = { provider = id }, label = { Text(label) })
            }
        }
        OutlinedTextField(
            key, { key = it }, label = { Text(stringResource(R.string.api_key)) }, placeholder = { Text(stringResource(R.string.api_key_hint)) },
            singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        OutlinedTextField(model, { model = it }, label = { Text(stringResource(R.string.model_optional)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Note(stringResource(R.string.key_note))
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    if (!tokenLocked) s.setDeviceToken(token)
                    s.setAiProvider(provider); s.setAiKey(key); s.setAiModel(model)
                    result = context.getString(R.string.saved)
                }
            }) { Text(stringResource(R.string.save)) }
            OutlinedButton(onClick = {
                scope.launch {
                    if (!tokenLocked) s.setDeviceToken(token)
                    s.setAiProvider(provider); s.setAiKey(key); s.setAiModel(model)
                    result = context.getString(R.string.checking)
                    result = app.bridge.health().message
                }
            }) { Text(stringResource(R.string.test_connection)) }
        }
        result?.let { Note(it) }
    }
}

@Suppress("unused")
private fun Context.str(id: Int) = getString(id)
