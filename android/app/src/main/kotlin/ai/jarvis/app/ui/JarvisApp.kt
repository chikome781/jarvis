package ai.jarvis.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.jarvis.app.R
import ai.jarvis.app.conversation.StepLabels
import ai.jarvis.app.conversation.VoiceSession
import ai.jarvis.app.voice.AudioCapture
import ai.jarvis.core.Step

/**
 * v3.1 main screen — a clean, Gemini-Live-like conversation:
 * compact top bar, the transcript, an animated orb while Jarvis is busy,
 * and an input bar with a mic that sits above the navigation bar / keyboard.
 * Permissions live in Settings → Setup; only a small chip shows here when
 * something critical is missing.
 */
@Composable
fun JarvisApp(
    running: Boolean,
    pendingConfirm: AgentViewModel.PendingConfirm?,
    pendingQuestion: AgentViewModel.PendingQuestion?,
    onSubmit: (String) -> Unit,
    onStop: () -> Unit,
    onMic: () -> Unit,
    onEndVoice: () -> Unit,
    onConfirm: (Boolean) -> Unit,
    onAnswer: (String?) -> Unit,
    onClearTranscript: () -> Unit,
    onRequestPermissions: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    val lines by VoiceSession.lines.collectAsStateWithLifecycle()
    val state by VoiceSession.state.collectAsStateWithLifecycle()
    val err by VoiceSession.error.collectAsStateWithLifecycle()
    val setup by SetupStatus.state.collectAsStateWithLifecycle()
    val level by AudioCapture.level.collectAsStateWithLifecycle()

    if (page != null) {
        SettingsScreen(startPage = page!!, onBack = { page = null }, onRequestPermissions = onRequestPermissions)
        return
    }

    var input by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val active = state.phase.active || running

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(56.dp)
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Jarvis", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (active) VoiceSession.describe(state) else stringResource(R.string.status_ready),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (setup.criticalMissing > 0) {
                    AssistChip(
                        onClick = { page = "setup" },
                        label = { Text(stringResource(R.string.setup_chip), fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(16.dp)) },
                        colors = AssistChipDefaults.assistChipColors(
                            labelColor = MaterialTheme.colorScheme.tertiary,
                            leadingIconContentColor = MaterialTheme.colorScheme.tertiary,
                        ),
                        modifier = Modifier.height(30.dp),
                    )
                }
                IconButton(onClick = { page = "home" }) {
                    Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.settings))
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.clear_conversation)) },
                            onClick = { menu = false; onClearTranscript() },
                        )
                    }
                }
            }
        },
        bottomBar = {
            Composer(
                input = input,
                onInputChange = { input = it },
                active = active,
                onSend = { if (input.isNotBlank()) { onSubmit(input); input = "" } },
                onMic = onMic,
                onStop = { if (running) onStop() else onEndVoice() },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            err?.let { e ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(e, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { VoiceSession.error(null) }) { Icon(Icons.Default.Close, null, Modifier.size(18.dp)) }
                    }
                }
            }

            if (lines.isEmpty() && !active) {
                EmptyState(level = level, onSuggestion = onSubmit, modifier = Modifier.weight(1f))
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(lines, key = { it.id }) { line -> Bubble(line) }
                }
                AnimatedVisibility(visible = active, enter = fadeIn(), exit = fadeOut()) {
                    LivePanel(state = state, level = level)
                }
            }
        }
    }

    pendingConfirm?.let { ConfirmDialog(step = it.step, onAnswer = onConfirm) }
    pendingQuestion?.let { QuestionDialog(pending = it, onAnswer = onAnswer) }
}

@Composable
private fun EmptyState(level: Float, onSuggestion: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Orb(VoiceSession.Phase.OFF, level, size = 112.dp)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.empty_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 340.dp),
        )
        Spacer(Modifier.height(20.dp))
        val suggestions = listOf(
            stringResource(R.string.suggest_1),
            stringResource(R.string.suggest_2),
            stringResource(R.string.suggest_3),
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
            items(suggestions) { s ->
                SuggestionChip(onClick = { onSuggestion(s) }, label = { Text(s, fontSize = 13.sp, maxLines = 1) })
            }
        }
    }
}

/** Orb + what Jarvis is doing right now (the current step while acting). */
@Composable
private fun LivePanel(state: VoiceSession.State, level: Float) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Orb(state.phase, level, size = 56.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(state.phase.label, style = MaterialTheme.typography.titleSmall)
            if (state.detail.isNotBlank() && state.phase != VoiceSession.Phase.SPEAKING) {
                Text(
                    state.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Bubble(line: VoiceSession.Line) {
    val cs = MaterialTheme.colorScheme
    when (line.kind) {
        VoiceSession.Kind.STEP -> Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).background(cs.tertiary, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(line.text, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        else -> {
            val user = line.kind == VoiceSession.Kind.USER
            val error = line.kind == VoiceSession.Kind.ERROR
            Box(Modifier.fillMaxWidth(), contentAlignment = if (user) Alignment.CenterEnd else Alignment.CenterStart) {
                Surface(
                    color = when { user -> cs.primaryContainer; error -> cs.errorContainer; else -> cs.surfaceVariant },
                    shape = RoundedCornerShape(
                        topStart = 18.dp, topEnd = 18.dp,
                        bottomStart = if (user) 18.dp else 6.dp, bottomEnd = if (user) 6.dp else 18.dp,
                    ),
                    modifier = Modifier.widthIn(max = 300.dp),
                ) {
                    Text(
                        line.text,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                        color = when { user -> cs.onPrimaryContainer; error -> cs.onErrorContainer; else -> cs.onSurface },
                    )
                }
            }
        }
    }
}

@Composable
private fun Composer(
    input: String,
    onInputChange: (String) -> Unit,
    active: Boolean,
    onSend: () -> Unit,
    onMic: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = input,
                onValueChange = onInputChange,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                placeholder = { Text(stringResource(R.string.input_hint), style = MaterialTheme.typography.bodyLarge) },
                textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                maxLines = 4,
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
            )
            Spacer(Modifier.width(8.dp))
            when {
                input.isNotBlank() -> FilledIconButton(onClick = onSend, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.send))
                }
                active -> FilledIconButton(
                    onClick = onStop,
                    modifier = Modifier.size(48.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Icon(Icons.Default.Stop, contentDescription = stringResource(R.string.stop)) }
                else -> FilledIconButton(onClick = onMic, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Mic, contentDescription = stringResource(R.string.talk))
                }
            }
        }
    }
}

@Composable
private fun ConfirmDialog(step: Step, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text(stringResource(R.string.confirm_title)) },
        text = { Text(stringResource(R.string.confirm_text, StepLabels.describe(step))) },
        confirmButton = { Button(onClick = { onAnswer(true) }) { Text(stringResource(R.string.yes)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.no)) } },
    )
}

@Composable
private fun QuestionDialog(pending: AgentViewModel.PendingQuestion, onAnswer: (String?) -> Unit) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { onAnswer(null) },
        title = { Text(stringResource(R.string.question_title)) },
        text = {
            Column {
                Text(pending.question)
                Spacer(Modifier.height(12.dp))
                if (pending.options.isNotEmpty()) {
                    pending.options.forEach { option -> TextButton(onClick = { onAnswer(option) }) { Text(option) } }
                } else {
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it },
                        singleLine = true,
                        visualTransformation = if (pending.secret) PasswordVisualTransformation()
                        else androidx.compose.ui.text.input.VisualTransformation.None,
                    )
                }
            }
        },
        confirmButton = {
            if (pending.options.isEmpty()) Button(onClick = { onAnswer(value) }) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = { onAnswer(null) }) { Text(stringResource(R.string.cancel)) } },
    )
}
