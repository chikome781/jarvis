package ai.jarvis.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import ai.jarvis.app.conversation.VoiceSession

@Composable
fun JarvisAvatar(
    phase: VoiceSession.Phase,
    listenLevel: Float,
    speechLevel: Float,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { ctx -> JarvisAvatarView(ctx) },
        update = { view -> view.updateState(phase, listenLevel, speechLevel) },
        modifier = modifier,
    )
}
