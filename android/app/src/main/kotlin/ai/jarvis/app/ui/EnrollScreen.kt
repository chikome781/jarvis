package ai.jarvis.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.jarvis.app.JarvisApp
import ai.jarvis.app.R
import ai.jarvis.app.conversation.VoiceAssistantService
import ai.jarvis.app.conversation.VoiceSession
import ai.jarvis.app.voice.AudioCapture
import ai.jarvis.app.voice.WakeWordEngine
import ai.jarvis.core.voice.Wav
import ai.jarvis.core.voice.WakeProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v3.1 — "Hey Jarvis" voice training, like the Hey Google setup: the user
 * says the phrase [TAKES] times; each take is checked by the on-device model
 * and the personal profile (accent-calibrated threshold + his takes'
 * embeddings) is saved. The wake-word mic is paused meanwhile.
 */
private const val TAKES = 5

@Composable
fun EnrollScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val scope = rememberCoroutineScope()
    val level by AudioCapture.level.collectAsStateWithLifecycle()
    var count by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf(context.getString(R.string.enroll_ready)) }
    var recording by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val takes = remember { mutableListOf<WakeProfile.Take>() }

    DisposableEffect(Unit) {
        onDispose {
            job?.cancel()
            scope.launch { if (app.settings.snapshot().wakeWord) VoiceAssistantService.arm(context.applicationContext) }
        }
    }

    fun start() {
        takes.clear(); count = 0; done = false
        job = scope.launch {
            VoiceAssistantService.pauseWake(context)
            delay(400)
            val detector = withContext(Dispatchers.Default) { WakeWordEngine.createDetector(context) }
            try {
                var misses = 0
                while (takes.size < TAKES && misses < 6) {
                    recording = true
                    status = context.getString(R.string.enroll_say, takes.size + 1, TAKES)
                    val r = AudioCapture.recordUtterance(startTimeoutMs = 6_000, endSilenceMs = 600, maxMs = 4_000)
                    recording = false
                    if (r !is AudioCapture.Result.Audio) { misses++; status = context.getString(R.string.enroll_not_heard); delay(900); continue }
                    val take = withContext(Dispatchers.Default) {
                        val (pcm, _) = Wav.decode(r.wav)
                        WakeProfile.analyzeTake(detector, pcm)
                    }
                    if (take == null) { misses++; status = context.getString(R.string.enroll_not_heard); delay(900); continue }
                    takes += take
                    count = takes.size
                    status = context.getString(R.string.enroll_got, "%.2f".format(take.bestScore))
                    delay(700)
                }
                if (takes.size >= WakeProfile.MIN_TAKES) {
                    val snap = app.settings.snapshot()
                    val profile = WakeProfile.build(takes, snap.wakeThreshold)
                    app.settings.setWakeProfile(profile.serialize())
                    done = true
                    status = context.getString(R.string.enroll_done, "%.2f".format(profile.scoreThreshold))
                } else {
                    status = context.getString(R.string.enroll_failed)
                }
            } finally {
                recording = false
                runCatching { detector.close() }
            }
        }
    }

    PageScaffold(stringResource(R.string.voice_training), onBack = onDone) {
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Orb(if (recording) VoiceSession.Phase.LISTENING else VoiceSession.Phase.OFF, level, size = 120.dp)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            repeat(TAKES) { i ->
                Box(
                    Modifier.padding4().size(10.dp).background(
                        if (i < count) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, CircleShape,
                    ),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(status, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Note(stringResource(R.string.enroll_explain))
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (job?.isActive != true) {
                Button(onClick = { start() }) { Text(stringResource(if (done || count > 0) R.string.enroll_again else R.string.enroll_start)) }
            }
            OutlinedButton(onClick = {
                scope.launch { app.settings.setWakeProfile(""); count = 0; done = false; status = context.getString(R.string.enroll_cleared) }
            }) { Text(stringResource(R.string.enroll_clear)) }
        }
    }
}

private fun Modifier.padding4() = this.padding(horizontal = 4.dp)
