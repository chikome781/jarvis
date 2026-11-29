package ai.jarvis.app.ui

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.jarvis.app.JarvisApp
import ai.jarvis.app.access.AccessibilityBridge
import kotlinx.coroutines.launch

/**
 * Settings.
 *
 * Server, AI provider + key + model, permissions and behaviour.
 * The AI key is encrypted with the Android Keystore and only sent to the
 * user's own relay, which does all the thinking.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val settings = app.settings
    val scope = rememberCoroutineScope()

    var serverUrl by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var locale by remember { mutableStateOf("fa-IR") }
    var speak by remember { mutableStateOf(true) }
    var confirmRisky by remember { mutableStateOf(true) }
    var autoListen by remember { mutableStateOf(false) }
    var maxIterations by remember { mutableStateOf(40f) }
    var aiProvider by remember { mutableStateOf("gemini") }
    var aiKey by remember { mutableStateOf("") }
    var aiModel by remember { mutableStateOf("") }
    var health by remember { mutableStateOf<String?>(null) }
    var wakeOn by remember { mutableStateOf(true) }
    var voiceMode by remember { mutableStateOf("auto") }
    var ttsVoice by remember { mutableStateOf("Charon") }
    var wakeThreshold by remember { mutableStateOf(0.5f) }
    var stopListen by remember { mutableStateOf(true) }
    var userName by remember { mutableStateOf("عرفان") }
    var faVoice by remember { mutableStateOf<Boolean?>(null) }
    var saved by remember { mutableStateOf(false) }
    val accessibilityOn by AccessibilityBridge.connected.collectAsStateSafe()

    LaunchedEffect(Unit) {
        val snap = settings.snapshot()
        serverUrl = snap.serverUrl
        token = snap.deviceToken
        locale = snap.locale
        speak = snap.speakReplies
        confirmRisky = snap.confirmRisky
        autoListen = snap.autoListen
        maxIterations = snap.maxIterations.toFloat()
        aiProvider = snap.aiProvider
        aiKey = snap.aiKey
        aiModel = snap.aiModel
        wakeOn = snap.wakeWord
        voiceMode = snap.voiceMode
        ttsVoice = snap.ttsVoice
        wakeThreshold = snap.wakeThreshold
        stopListen = snap.stopListen
        userName = snap.userName
        faVoice = runCatching {
            val sp = ai.jarvis.app.voice.Speaker(context.applicationContext, app.bridge)
            val ok = sp.androidVoiceAvailable(snap.locale)
            sp.shutdown()
            ok
        }.getOrNull()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("تنظیمات") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "بازگشت")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SectionTitle("سرور")
            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("آدرس سرور") },
                placeholder = { Text("https://your-jarvis.vercel.app") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text("توکن دستگاه") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            )
            Text(
                "این توکن فقط اجازه‌ی اتصال این گوشی به سرور شماست.",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SectionTitle("هوش مصنوعی (مغز)")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PROVIDERS.forEach { (id, label) ->
                    FilterChip(
                        selected = aiProvider == id,
                        onClick = { aiProvider = id },
                        label = { Text(label) },
                    )
                }
            }
            OutlinedTextField(
                value = aiKey,
                onValueChange = { aiKey = it },
                label = { Text("کلید API") },
                placeholder = { Text("خالی = استفاده از کلید روی سرور") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                value = aiModel,
                onValueChange = { aiModel = it },
                label = { Text("مدل (اختیاری)") },
                placeholder = { Text(DEFAULT_MODELS[aiProvider] ?: "") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
            )
            Text(
                "کلید رمزنگاری‌شده (Android Keystore) روی گوشی می‌ماند و فقط با HTTPS به سرور خودت می‌رود؛ " +
                    "سرور آن را فقط برای همان درخواست استفاده می‌کند و ذخیره نمی‌کند. همه‌ی پردازش روی سرور است.",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Button(
                onClick = {
                    scope.launch {
                        settings.setServerUrl(serverUrl)
                        settings.setDeviceToken(token)
                        settings.setLocale(locale)
                        settings.setSpeakReplies(speak)
                        settings.setConfirmRisky(confirmRisky)
                        settings.setAutoListen(autoListen)
                        settings.setMaxIterations(maxIterations.toInt())
                        settings.setAiProvider(aiProvider)
                        settings.setAiKey(aiKey)
                        settings.setAiModel(aiModel)
                        settings.setWakeWord(wakeOn)
                        settings.setVoiceMode(voiceMode)
                        settings.setTtsVoice(ttsVoice)
                        settings.setWakeThreshold(wakeThreshold)
                        settings.setStopListen(stopListen)
                        settings.setUserName(userName)
                        if (wakeOn) ai.jarvis.app.conversation.VoiceAssistantService.arm(context)
                        else ai.jarvis.app.conversation.VoiceAssistantService.shutdown(context)
                        saved = true
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (saved) "ذخیره شد ✓" else "ذخیره") }

            TextButton(
                onClick = {
                    scope.launch {
                        health = "در حال بررسی…"
                        health = app.bridge.health().message
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("تست اتصال (بعد از ذخیره)") }
            health?.let { Text(it, fontSize = 12.sp) }

            SectionTitle("دسترسی‌ها")
            SettingRow(
                title = "سرویس دسترسی (Accessibility)",
                subtitle = if (accessibilityOn) "فعال است" else "خاموش است — بدون آن Jarvis صفحه را نمی‌بیند",
            ) {
                TextButton(onClick = {
                    context.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) { Text("باز کردن") }
            }
            SettingRow(
                title = "ضبط صفحه",
                subtitle = "برای دیدن تصاویر و ویدیوها لازم است",
            ) {
                TextButton(onClick = {
                    context.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) { Text("باز کردن") }
            }

            SPECIAL_ACCESS.forEach { (title, action) ->
                SettingRow(title = title, subtitle = null) {
                    TextButton(onClick = { openSpecial(context, action) }) { Text("باز کردن") }
                }
            }

            SectionTitle("حالت صوتی (نسخه‌ی ۳)")
            SettingRow(
                title = "کلمه‌ی بیدارباش «Hey Jarvis»",
                subtitle = "همیشه گوش می‌دهد (حتی با صفحه‌ی خاموش). بعد از تغییر «ذخیره» را بزنید.",
            ) {
                Switch(checked = wakeOn, onCheckedChange = { wakeOn = it })
            }
            Text("حساسیت: ${"%.2f".format(wakeThreshold)} (کمتر = حساس‌تر، بیدار شدن اشتباهی بیشتر)", fontSize = 12.sp)
            Slider(value = wakeThreshold, onValueChange = { wakeThreshold = it }, valueRange = 0.2f..0.9f)
            SettingRow(title = "گوش دادن به «بسه / وایسا» وسط کار", subtitle = "ممکن است گوشی هر چند ثانیه بوق کوچکی بزند") {
                Switch(checked = stopListen, onCheckedChange = { stopListen = it })
            }
            OutlinedTextField(
                value = userName,
                onValueChange = { userName = it },
                label = { Text("اسم شما (جارویس شما را این‌طور صدا می‌زند)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            Text(
                when (faVoice) {
                    true -> "صدای فارسی اندروید روی گوشی هست."
                    false -> "صدای فارسی اندروید روی گوشی نیست؛ «خودکار» از صدای سرور (Gemini) استفاده می‌کند."
                    null -> "در حال بررسی صدای فارسی گوشی…"
                },
                fontSize = 12.sp,
            )
            Text("موتور صدا", fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("auto" to "خودکار", "android" to "اندروید", "server" to "سرور").forEach { (id, label) ->
                    FilterChip(selected = voiceMode == id, onClick = { voiceMode = id }, label = { Text(label) })
                }
            }
            Text("صدای سرور", fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Charon" to "مرد ۱", "Puck" to "مرد ۲", "Kore" to "زن ۱", "Aoede" to "زن ۲").forEach { (id, label) ->
                    FilterChip(selected = ttsVoice == id, onClick = { ttsVoice = id }, label = { Text(label) })
                }
            }
            TextButton(onClick = {
                scope.launch {
                    settings.setVoiceMode(voiceMode)
                    settings.setTtsVoice(ttsVoice)
                    settings.setUserName(userName)
                    val sp = ai.jarvis.app.voice.Speaker(context.applicationContext, app.bridge)
                    sp.speak("سلام ${userName}! من جارویس هستم.", settings.snapshot())
                    sp.shutdown()
                }
            }) { Text("امتحان صدا") }
            SettingRow(
                title = "نمایش وضعیت روی برنامه‌های دیگر",
                subtitle = "با روشن بودن Accessibility لازم نیست؛ وگرنه این اجازه را بدهید",
            ) {
                TextButton(onClick = {
                    context.startActivity(
                        android.content.Intent(
                            android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:${context.packageName}"),
                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) { Text("باز کردن") }
            }

            SectionTitle("رفتار")
            SettingRow(title = "خواندن پاسخ‌ها با صدا", subtitle = null) {
                Switch(checked = speak, onCheckedChange = { speak = it })
            }
            SettingRow(title = "تأیید قبل از کارهای حساس", subtitle = "تماس، ارسال، حذف، نصب") {
                Switch(checked = confirmRisky, onCheckedChange = { confirmRisky = it })
            }
            SettingRow(title = "گوش دادن خودکار در شروع", subtitle = null) {
                Switch(checked = autoListen, onCheckedChange = { autoListen = it })
            }

            SectionTitle("زبان")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("fa-IR" to "فارسی", "en-US" to "English").forEach { (tag, label) ->
                    Button(
                        onClick = { locale = tag },
                        enabled = locale != tag,
                    ) { Text(label) }
                }
            }

            SectionTitle("سقف مراحل")
            Text("حداکثر ${maxIterations.toInt()} مرحله برای هر فرمان", fontSize = 12.sp)
            Slider(
                value = maxIterations,
                onValueChange = { maxIterations = it },
                valueRange = 5f..100f,
                steps = 18,
            )

            SectionTitle("درباره")
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(14.dp)) {
                    Text("Jarvis ${ai.jarvis.app.BuildConfig.VERSION_NAME}", fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "مغز روی سرور شماست. گوشی فقط می‌شنود، می‌بیند و انجام می‌دهد.",
                        fontSize = 11.sp,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun SettingRow(title: String, subtitle: String?, trailing: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp)
            if (subtitle != null) {
                Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing()
    }
}

@Composable
private fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateSafe() =
    collectAsStateWithLifecycle()

private val PROVIDERS = listOf("gemini" to "Gemini", "openai" to "OpenAI", "openrouter" to "OpenRouter")

private val DEFAULT_MODELS = mapOf(
    "gemini" to "gemini-3.1-flash-lite",
    "openai" to "gpt-4o-mini",
    "openrouter" to "google/gemini-2.5-flash",
)

/** Special accesses Android only grants from a system screen (not a popup). */
private val SPECIAL_ACCESS = listOf(
    "دسترسی به همه‌ی فایل‌ها (جابه‌جایی Download→Music)" to android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
    "نصب برنامه‌های جدید" to android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
    "تغییر تنظیمات سیستم (آهنگ زنگ، روشنایی)" to android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
    "مزاحم نشوید / سایلنت" to android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,
    "حذف از بهینه‌سازی باتری (سامسونگ سرویس را نکشد)" to android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
)

private fun openSpecial(context: android.content.Context, action: String) {
    val needsPackage = action != android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS
    val intent = android.content.Intent(action).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    if (needsPackage) intent.data = android.net.Uri.parse("package:${context.packageName}")
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        context.startActivity(
            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.parse("package:${context.packageName}"))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
