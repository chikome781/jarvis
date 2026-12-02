package ai.jarvis.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.jarvis.app.R
import ai.jarvis.app.conversation.StepLabels
import ai.jarvis.app.conversation.VoiceSession
import ai.jarvis.app.ui.theme.ArcAmber
import ai.jarvis.app.ui.theme.ArcBlue
import ai.jarvis.app.ui.theme.ArcCyan
import ai.jarvis.app.ui.theme.ArcViolet
import ai.jarvis.app.voice.AudioCapture
import ai.jarvis.core.Step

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
    val speechLevel by VoiceSession.speechLevel.collectAsStateWithLifecycle()

    if (page != null) {
        SettingsScreen(startPage = page!!, onBack = { page = null }, onRequestPermissions = onRequestPermissions)
        return
    }

    var input by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var stageCollapsed by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val active = state.phase.active || running
    val cs = MaterialTheme.colorScheme

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    Scaffold(
        containerColor = cs.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(Modifier.fillMaxWidth().background(cs.background)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .height(54.dp)
                        .padding(start = 18.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val dotColor = if (active) phaseAccent(state.phase) else cs.primary.copy(alpha = 0.75f)
                    Box(Modifier.size(8.dp).background(dotColor, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Jarvis", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (active) VoiceSession.describe(state) else stringResource(R.string.status_ready),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) phaseAccent(state.phase) else cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (setup.criticalMissing > 0) {
                        Surface(
                            onClick = { page = "setup" },
                            color = cs.tertiaryContainer,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.45f)),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(14.dp), tint = cs.tertiary)
                                Spacer(Modifier.width(5.dp))
                                Text(stringResource(R.string.setup_chip), style = MaterialTheme.typography.labelSmall, color = cs.tertiary)
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    IconButton(onClick = { page = "home" }) {
                        Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.settings), tint = cs.onSurfaceVariant)
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more), tint = cs.onSurfaceVariant)
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.clear_conversation)) },
                                onClick = { menu = false; onClearTranscript() },
                            )
                        }
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = cs.outlineVariant)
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
                    color = cs.errorContainer,
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.35f)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(e, style = MaterialTheme.typography.bodySmall, color = cs.onErrorContainer, modifier = Modifier.weight(1f))
                        IconButton(onClick = { VoiceSession.error(null) }) {
                            Icon(Icons.Default.Close, null, Modifier.size(18.dp), tint = cs.onErrorContainer)
                        }
                    }
                }
            }

            if (lines.isEmpty() && !active) {
                EmptyState(
                    listenLevel = level,
                    speechLevel = speechLevel,
                    onMic = onMic,
                    onSuggestion = onSubmit,
                    modifier = Modifier.weight(1f),
                )
            } else {
                AvatarStage(
                    state = state,
                    listenLevel = level,
                    speechLevel = speechLevel,
                    collapsed = stageCollapsed && !active,
                    onToggleCollapse = { stageCollapsed = !stageCollapsed },
                    onTapAvatar = { if (active) { if (running) onStop() else onEndVoice() } else onMic() },
                )

                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(lines, key = { it.id }) { line -> Bubble(line) }
                }
            }
        }
    }

    pendingConfirm?.let { ConfirmDialog(step = it.step, onAnswer = onConfirm) }
    pendingQuestion?.let { QuestionDialog(pending = it, onAnswer = onAnswer) }
}

private fun phaseAccent(phase: VoiceSession.Phase): Color = when (phase) {
    VoiceSession.Phase.LISTENING -> ArcCyan
    VoiceSession.Phase.THINKING -> ArcViolet
    VoiceSession.Phase.ACTING -> ArcAmber
    else -> ArcBlue
}

@Composable
private fun AvatarStage(
    state: VoiceSession.State,
    listenLevel: Float,
    speechLevel: Float,
    collapsed: Boolean,
    onToggleCollapse: () -> Unit,
    onTapAvatar: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val accent = if (state.phase.active) phaseAccent(state.phase) else cs.outline
    Surface(
        color = Color.Black,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = if (state.phase.active) 0.55f else 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        if (collapsed) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleCollapse)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JarvisAvatar(
                    phase = state.phase,
                    listenLevel = listenLevel,
                    speechLevel = speechLevel,
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    VoiceSession.describe(state),
                    style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content),
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = cs.onSurfaceVariant)
            }
        } else {
            Box(Modifier.fillMaxWidth().height(206.dp)) {
                JarvisAvatar(
                    phase = state.phase,
                    listenLevel = listenLevel,
                    speechLevel = speechLevel,
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(onClick = onTapAvatar),
                )
                AnimatedVisibility(
                    visible = state.phase.active,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                ) {
                    Surface(
                        color = Color(0xCC06090F),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.5.dp, accent.copy(alpha = 0.4f)),
                    ) {
                        Text(
                            VoiceSession.describe(state),
                            style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Content),
                            color = accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp).widthIn(max = 260.dp),
                        )
                    }
                }
                if (!state.phase.active) {
                    IconButton(
                        onClick = onToggleCollapse,
                        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(32.dp),
                    ) {
                        Icon(
                            Icons.Default.KeyboardArrowUp,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(
    listenLevel: Float,
    speechLevel: Float,
    onMic: () -> Unit,
    onSuggestion: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            color = Color.Black,
            shape = RoundedCornerShape(28.dp),
            border = BorderStroke(1.dp, cs.outlineVariant),
            modifier = Modifier
                .size(236.dp)
                .clip(RoundedCornerShape(28.dp))
                .clickable(onClick = onMic),
        ) {
            JarvisAvatar(
                phase = VoiceSession.Phase.OFF,
                listenLevel = listenLevel,
                speechLevel = speechLevel,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(
            stringResource(R.string.empty_title),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.empty_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 310.dp),
        )
        Spacer(Modifier.height(22.dp))
        val suggestions = listOf(
            stringResource(R.string.suggest_1),
            stringResource(R.string.suggest_2),
            stringResource(R.string.suggest_3),
        )
        Column(
            Modifier.fillMaxWidth().widthIn(max = 380.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            suggestions.forEach { s ->
                Surface(
                    onClick = { onSuggestion(s) },
                    color = cs.surface,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            s,
                            style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                            color = cs.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Bubble(line: VoiceSession.Line) {
    val cs = MaterialTheme.colorScheme
    when (line.kind) {
        VoiceSession.Kind.STEP -> Surface(
            color = cs.surface,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(0.5.dp, cs.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(6.dp).background(cs.tertiary.copy(alpha = 0.85f), CircleShape))
                Spacer(Modifier.width(9.dp))
                Text(
                    line.text,
                    style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        VoiceSession.Kind.USER -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(
                color = cs.primaryContainer,
                border = BorderStroke(1.dp, cs.outline),
                shape = RoundedCornerShape(
                    topStart = 20.dp, topEnd = 20.dp,
                    bottomStart = 20.dp, bottomEnd = 6.dp,
                ),
                modifier = Modifier.widthIn(max = 290.dp),
            ) {
                Text(
                    line.text,
                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    color = cs.onPrimaryContainer,
                )
            }
        }
        VoiceSession.Kind.ERROR -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            Surface(
                color = cs.errorContainer,
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.35f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Text(
                    line.text,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    color = cs.onErrorContainer,
                )
            }
        }
        VoiceSession.Kind.JARVIS -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            Surface(
                color = cs.surface,
                border = BorderStroke(1.dp, cs.outlineVariant),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(0.92f),
            ) {
                Text(
                    line.text,
                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 11.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    color = cs.onSurface,
                )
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
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .background(cs.background)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Surface(
            color = cs.surface,
            shape = RoundedCornerShape(26.dp),
            border = BorderStroke(1.dp, if (active) cs.primary.copy(alpha = 0.45f) else cs.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = input,
                    onValueChange = onInputChange,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 9.dp),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = cs.onSurface,
                        textDirection = TextDirection.Content,
                    ),
                    cursorBrush = SolidColor(cs.primary),
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend() }),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (input.isEmpty()) {
                                Text(
                                    stringResource(R.string.input_hint),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            inner()
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
                when {
                    input.isNotBlank() -> FilledIconButton(
                        onClick = onSend,
                        modifier = Modifier.size(40.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.send), modifier = Modifier.size(19.dp))
                    }
                    active -> FilledIconButton(
                        onClick = onStop,
                        modifier = Modifier.size(40.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = cs.error,
                            contentColor = Color.White,
                        ),
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = stringResource(R.string.stop), modifier = Modifier.size(20.dp))
                    }
                    else -> FilledIconButton(
                        onClick = onMic,
                        modifier = Modifier.size(40.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = cs.primaryContainer,
                            contentColor = cs.primary,
                        ),
                    ) {
                        Icon(Icons.Default.Mic, contentDescription = stringResource(R.string.talk), modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfirmDialog(step: Step, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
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
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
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
