package ai.jarvis.app.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.content.ContextCompat
import ai.jarvis.app.access.AccessibilityBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * v3.1 — one place that knows whether each permission / special access is on.
 *
 * The v3.0 banner stayed red after Erfan enabled accessibility because it only
 * trusted an in-memory "connected" flag. Now accessibility is checked three
 * ways (the secure setting, parsed with ComponentName so both the full and the
 * short ".access.AccessibilityBridge" forms match; AccessibilityManager's
 * enabled list; and the live service flag), every card is re-read on
 * onResume, and a ContentObserver refreshes it the moment the setting changes.
 */
object SetupStatus {

    enum class Access { ON, OFF, ENABLED_NOT_RUNNING }

    data class Snapshot(
        val accessibility: Access = Access.OFF,
        val mic: Boolean = false,
        val notifications: Boolean = false,
        val phoneSms: Boolean = false,
        val contacts: Boolean = false,
        val defaultAssistant: Boolean = false,
        val overlay: Boolean = false,
        val battery: Boolean = false,
        val allFiles: Boolean = false,
        val writeSettings: Boolean = false,
        val dnd: Boolean = false,
        val installApps: Boolean = false,
    ) {
        /** What Jarvis cannot work without: shown as a subtle chip on the main screen. */
        val criticalMissing: Int get() = listOf(accessibility == Access.ON, mic).count { !it }
        val missing: Int get() = listOf(
            accessibility == Access.ON, mic, notifications, phoneSms, contacts, defaultAssistant, battery,
        ).count { !it }
    }

    private val _state = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = _state.asStateFlow()
    private var observer: ContentObserver? = null

    fun refresh(context: Context) {
        val c = context.applicationContext
        fun granted(p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED
        _state.value = Snapshot(
            accessibility = accessibility(c),
            mic = granted(Manifest.permission.RECORD_AUDIO),
            notifications = if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.POST_NOTIFICATIONS)
            else (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).areNotificationsEnabled(),
            phoneSms = granted(Manifest.permission.CALL_PHONE) && granted(Manifest.permission.SEND_SMS),
            contacts = granted(Manifest.permission.READ_CONTACTS),
            defaultAssistant = isDefaultAssistant(c),
            overlay = Settings.canDrawOverlays(c),
            battery = (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(c.packageName),
            allFiles = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true,
            writeSettings = Settings.System.canWrite(c),
            dnd = (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).isNotificationPolicyAccessGranted,
            installApps = c.packageManager.canRequestPackageInstalls(),
        )
    }

    /** Starts watching the accessibility settings so the UI flips the moment it changes. */
    fun watch(context: Context) {
        if (observer != null) return
        val c = context.applicationContext
        val o = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) = refresh(c)
        }
        runCatching {
            c.contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, o)
            c.contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, o)
        }
        observer = o
    }

    fun accessibility(c: Context): Access {
        val enabled = accessibilityEnabledInSettings(c)
        val running = AccessibilityBridge.instance != null || AccessibilityBridge.connected.value
        return when {
            running -> Access.ON
            enabled -> Access.ENABLED_NOT_RUNNING
            else -> Access.OFF
        }
    }

    /** True when the system has our service in its enabled list (string and manager checks). */
    fun accessibilityEnabledInSettings(c: Context): Boolean {
        val ours = ComponentName(c.packageName, AccessibilityBridge::class.java.name)
        val raw = runCatching { Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) }.getOrNull().orEmpty()
        if (matchesEnabledList(raw, ours)) return true
        val am = c.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
        return runCatching {
            am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { info ->
                val si = info.resolveInfo?.serviceInfo
                (si != null && si.packageName == ours.packageName && si.name == ours.className) ||
                    ComponentName.unflattenFromString(info.id ?: "") == ours
            }
        }.getOrDefault(false)
    }

    /** Parses ENABLED_ACCESSIBILITY_SERVICES (full and short "pkg/.Class" forms); see core AccessibilityIds. */
    fun matchesEnabledList(raw: String, ours: ComponentName): Boolean =
        ai.jarvis.core.AccessibilityIds.isEnabled(raw, ours.packageName, ours.className)

    fun isDefaultAssistant(c: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = c.getSystemService(RoleManager::class.java)
            if (rm != null && runCatching { rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && rm.isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)) return true
        }
        return ai.jarvis.app.assist.JarvisInteractionService.ready
    }

    // ------------------------------------------------------------- deep links

    /** Opens the "Digital assistant app" screen (several fallbacks; Samsung differs). */
    fun openAssistantSettings(context: Context) {
        val tries = listOf(
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent("android.settings.MANAGE_ASSIST"),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (i in tries) {
            if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)) return
        }
    }

    /** Samsung: Settings → Advanced features → Side button. */
    fun openSideKeySettings(context: Context) {
        val tries = listOf(
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$SideKeySettingsActivity")),
            Intent("com.samsung.settings.SIDE_KEY_SETTINGS"),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$AdvancedFeaturesActivity")),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (i in tries) {
            if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)) return
        }
    }

    fun openAccessibility(context: Context) = start(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    fun openAppDetails(context: Context) = start(
        context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
    )

    fun openSpecial(context: Context, action: String) {
        val needsPackage = action != Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS
        val intent = Intent(action)
        if (needsPackage) intent.data = Uri.parse("package:${context.packageName}")
        if (!start(context, intent)) openAppDetails(context)
    }

    private fun start(context: Context, intent: Intent): Boolean =
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
}
