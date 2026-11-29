package ai.jarvis.app.assist

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import ai.jarvis.app.R
import ai.jarvis.app.conversation.VoiceAssistantService
import ai.jarvis.app.conversation.VoiceSession
import ai.jarvis.app.ui.MainActivity
import ai.jarvis.app.ui.Orb
import ai.jarvis.app.ui.StatusOverlay
import ai.jarvis.app.ui.theme.JarvisTheme
import ai.jarvis.app.voice.AudioCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * v3.1 — what opens when the user long-presses the side key / swipes from a
 * corner with Jarvis as the default digital assistant: a Gemini-Live-style
 * sheet over the current app with the orb, the live transcript and three
 * buttons. It starts listening immediately («بله عرفان!»).
 *
 * The conversation itself runs in VoiceAssistantService (a microphone
 * foreground service started from here while the session is visible), so it
 * survives when the sheet hides itself to let Jarvis act on the phone.
 */
class JarvisSession(context: Context) : VoiceInteractionSession(context),
    LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    private var scope: CoroutineScope? = null
    /** True when WE hid the sheet so a task can use the screen (the conversation goes on). */
    private var hidingForTask = false

    override fun onCreate() {
        super.onCreate()
        savedState.performAttach()
        savedState.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        window?.window?.let { w ->
            WindowCompat.setDecorFitsSystemWindows(w, false)
            w.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
    }

    override fun onCreateContentView(): View = ComposeView(context).apply {
        setViewTreeLifecycleOwner(this@JarvisSession)
        setViewTreeSavedStateRegistryOwner(this@JarvisSession)
        setViewTreeViewModelStoreOwner(this@JarvisSession)
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent {
            JarvisTheme(darkTheme = true) {
                AssistSheet(
                    onClose = { closeSession() },
                    onMic = { VoiceAssistantService.converseNow(context) },
                    onStop = { stopOrEnd() },
                    onOpenApp = { openApp() },
                )
            }
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        hidingForTask = false
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        VoiceSession.overlayVisible.value = true
        StatusOverlay.update(VoiceSession.state.value)
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        // Start talking right away (FGS of type microphone, allowed while the sheet is visible).
        if (!VoiceSession.state.value.phase.active || VoiceSession.state.value.phase == VoiceSession.Phase.ACTING) {
            if (!VoiceAssistantService.converseNow(context)) fallbackToActivity()
        }
        var wasActive = false
        s.launch {
            // Service accepted the intent but could not go foreground (Android
            // background-start rules): hand over to the activity.
            kotlinx.coroutines.delay(3000)
            if (!wasActive && !VoiceSession.state.value.phase.active) fallbackToActivity()
        }
        s.launch {
            VoiceSession.state.collect { st ->
                if (st.phase.active) wasActive = true
                when {
                    // Let the phone be seen while Jarvis works; the pill shows progress.
                    st.phase == VoiceSession.Phase.ACTING -> { hidingForTask = true; hide() }
                    // Conversation over (goodbye / silence): close the sheet.
                    wasActive && !st.phase.active -> finish()
                }
            }
        }
    }

    override fun onHide() {
        super.onHide()
        VoiceSession.overlayVisible.value = false
        scope?.cancel()
        scope = null
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) lifecycleRegistry.currentState = Lifecycle.State.CREATED
        // The user dismissed the sheet (back / tap outside): end the conversation,
        // unless we hid it ourselves for a task.
        if (!hidingForTask && VoiceSession.state.value.phase.active) VoiceAssistantService.end(context)
        StatusOverlay.update(VoiceSession.state.value)
    }

    override fun onDestroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        store.clear()
        super.onDestroy()
    }

    private fun closeSession() {
        VoiceAssistantService.end(context)
        finish()
    }

    private fun stopOrEnd() {
        if (VoiceSession.state.value.phase == VoiceSession.Phase.ACTING) VoiceAssistantService.stopTask(context)
        else closeSession()
    }

    private fun openApp() {
        hidingForTask = true
        runCatching { startAssistantActivity(Intent(context, MainActivity::class.java)) }
        finish()
    }

    /** If the mic service could not start from here, let the activity start it. */
    private fun fallbackToActivity() {
        Log.w("JarvisAssist", "voice service refused from session; opening the activity")
        hidingForTask = true
        runCatching {
            startAssistantActivity(Intent(context, MainActivity::class.java).putExtra("start_listening", true))
        }
        finish()
    }
}

@Composable
private fun AssistSheet(onClose: () -> Unit, onMic: () -> Unit, onStop: () -> Unit, onOpenApp: () -> Unit) {
    val state by VoiceSession.state.collectAsStateWithLifecycle()
    val lines by VoiceSession.lines.collectAsStateWithLifecycle()
    val level by AudioCapture.level.collectAsStateWithLifecycle()
    val none = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .clickable(interactionSource = none, indication = null, onClick = onClose),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            color = Color(0xFF15171C),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(interactionSource = none, indication = null) { },
        ) {
            Column(
                Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.width(36.dp).height(4.dp).background(Color.White.copy(alpha = 0.25f), RoundedCornerShape(2.dp)))
                Spacer(Modifier.height(12.dp))
                val recent = lines.takeLast(3)
                Column(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    recent.forEach { l ->
                        Text(
                            l.text,
                            style = if (l.fromUser) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                            color = if (l.fromUser) Color.White.copy(alpha = 0.6f) else Color.White,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Start,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Orb(state.phase, level, size = 88.dp)
                Text(
                    VoiceSession.describe(state),
                    style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content),
                    color = Color.White.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    IconButton(onClick = onOpenApp) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.open_app), tint = Color.White)
                    }
                    if (state.phase.active) {
                        FilledIconButton(
                            onClick = onStop, modifier = Modifier.size(56.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF3A3F4B)),
                        ) { Icon(Icons.Default.Stop, stringResource(R.string.stop), tint = Color.White) }
                    } else {
                        FilledIconButton(onClick = onMic, modifier = Modifier.size(56.dp)) {
                            Icon(Icons.Default.Mic, stringResource(R.string.talk))
                        }
                    }
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, stringResource(R.string.close), tint = Color.White) }
                }
            }
        }
    }
}
