plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * The Android module.
 *
 * compileSdk / targetSdk are pinned to 35 and minSdk to 26. The v3 build broke
 * because the SDK version was left to a floating value and the installed
 * platform did not match. Here the versions are explicit, and the build fails
 * with a readable message if the SDK is missing (see the root README).
 */
android {
    namespace = "ai.jarvis.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "ai.jarvis.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "4.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        // v3.0: the wake-word engine (onnxruntime) ships native code. The
        // Galaxy A15 (and every phone sold in years) is arm64, so only that
        // ABI is packaged; this keeps the APK ~25 MB smaller.
        ndk { abiFilters += listOf("arm64-v8a") }

        // Personal build defaults (gradle -Pjarvis.serverUrl=... -Pjarvis.deviceToken=...).
        // Empty by default; the user can always change them in Settings.
        val jarvisServer = ((project.findProperty("jarvis.serverUrl") as String?)
            ?: System.getenv("JARVIS_SERVER_URL"))
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "https://jarvis-relay-azure.vercel.app"
        val jarvisToken = ((project.findProperty("jarvis.deviceToken") as String?)
            ?: System.getenv("JARVIS_DEVICE_TOKEN"))
            ?.trim()
            ?: ""
        fun esc(v: String) = v.replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"${esc(jarvisServer)}\"")
        buildConfigField("String", "DEFAULT_DEVICE_TOKEN", "\"${esc(jarvisToken)}\"")
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Signing is intentionally NOT configured here. See BUILD_GUIDE.md:
            // you add your own keystore, or build the debug APK.
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // Compress native libs in the APK (onnxruntime is 17 MB raw): a
        // smaller download for a personal sideload; extracted on install.
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = true
        disable += setOf(
            "GradleDependency", "OldTargetApi", "AndroidGradlePluginVersion",
            "PluralsCandidate", "ChromeOsAbiSupport", "SelectedPhotoAccess",
            // InlinedApi: every flagged constant is either used behind an explicit
            // Build.VERSION.SDK_INT guard (FOREGROUND_SERVICE_TYPE_MICROPHONE) or is
            // a Settings/Manifest constant that safely no-ops / is ignored on older
            // OS versions (data usage settings intent, runtime permission requests,
            // "all files access" settings intent).
            "InlinedApi",
            // UnusedAttribute: canTakeScreenshot in accessibility_service_config.xml
            // is simply ignored below API 30, which is the desired behaviour.
            "UnusedAttribute",
        )
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":core"))

    // Compose
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.13.1")
    // v3.1: per-app language (English / Persian) on every Android version.
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.3")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // Networking: OkHttp + kotlinx-serialization (no Retrofit needed for one endpoint)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // v3.0 wake word: openWakeWord ONNX models run with ONNX Runtime (MIT).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")

    // Tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
