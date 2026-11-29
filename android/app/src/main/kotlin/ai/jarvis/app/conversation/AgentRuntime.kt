package ai.jarvis.app.conversation

import android.app.Application
import ai.jarvis.app.JarvisApp
import ai.jarvis.app.access.AccessibilityBridge
import ai.jarvis.app.exec.AppResolver
import ai.jarvis.app.exec.CommsActions
import ai.jarvis.app.exec.DeviceActions
import ai.jarvis.app.exec.Executor
import ai.jarvis.app.exec.FileActions
import ai.jarvis.app.exec.MediaActions
import ai.jarvis.app.exec.ScreenController
import ai.jarvis.app.exec.SocialActions
import ai.jarvis.app.ui.ScreenCaptureHolder

/** Builds the device "hands and eyes" for the hands-free service (same stack as the chat screen). */
object AgentRuntime {
    fun executor(app: Application): Executor {
        val settings = (app as JarvisApp).settings
        val screen = ScreenController(
            bridgeProvider = { AccessibilityBridge.instance },
            screenshotProvider = { AccessibilityBridge.instance?.captureBlocking() ?: ScreenCaptureHolder.latest() },
        )
        return Executor(
            app, screen, DeviceActions(app), CommsActions(app), MediaActions(app, settings),
            FileActions(app), SocialActions(app), AppResolver(app),
        )
    }
}
