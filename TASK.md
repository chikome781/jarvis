Stop referencing the stale URL `jarvis-relay-one.vercel.app` in `HANDOFF_v3.3_FA.md`. The live production Vercel relay is `https://jarvis-relay-azure.vercel.app` (configured in `.github/workflows/build.yml`).

Here is the full product spec, what the recent v4.0 commit (`0037797`) tried to do, what is currently broken in CI and on my real phone (Samsung Galaxy A15, One UI, Persian/Farsi), and what I want you to audit, fix, and polish end-to-end:

### 1. Product Vision & UI / Avatar Requirements (Keep & Verify/Polish)
- **App**: Jarvis, a fast, hands-free Persian-first voice assistant + Android UI agent (Kotlin/Jetpack Compose + AccessibilityService in `android/`, Node.js + Python Edge-TTS relay in `server/`).
- **Theme**: True pitch-black OLED UI (`Color.kt`, `Theme.kt`, `Type.kt`, `colors.xml`). Clean, minimal, zero debug clutter/status spam.
- **Hologram AI Avatar (`JarvisAvatarView.kt`, `JarvisAvatar.kt`)**:
  - Futuristic glowing hologram AI head with live lip-sync/mouth & glow modulation driven by real audio levels during TTS playback (`Speaker.kt` -> `VoiceSession.kt`).
  - Displayed on the main screen (`JarvisApp.kt`), inside the side-key assistant sheet (`JarvisSession.kt`, sized cleanly around keyboard height ~316dp), and inside the compact floating top-corner overlay (`StatusOverlay.kt` at `Gravity.TOP or Gravity.END`) when acting outside the app.
- **Locked Server & Device Token (`build.gradle.kts`, `.github/workflows/build.yml`, `SettingsStore.kt`, `SettingsScreen.kt`)**:
  - Server URL is locked to `https://jarvis-relay-azure.vercel.app` and `JARVIS_DEVICE_TOKEN` is injected at CI build time from GitHub Secrets into `BuildConfig`.
  - Hide Relay URL and Device Token fields from Settings (`SettingsScreen.kt` -> `AdvancedPage` should only expose AI provider, API key, model, Save & Test Connection).

### 2. Immediate Compile Failures from Latest CI (`0037797` / run `46921328734`)
1. `JarvisAvatarView.kt` calls `.quadraticTo(...)` on `android.graphics.Path` (lines ~292, 294, 356, 365, 366, 400). `android.graphics.Path` uses `quadTo(...)`, not `quadraticTo`.
2. `Speaker.kt:290` has an `Unsupported escape sequence` Kotlin compile error. Check and fix any other compile/lint issues in `:app` and `:core`.

### 3. Critical Real-World Bugs Observed on Galaxy A15 (Must Fix Root Causes!)
1. **False confirmation loop (`«برگشت» رو انجام بدم؟ بگو آره یا نه.`)**:
   - On `"قربونت، ستینگ رو باز کن سریع، بدو"` it showed step `برنامه Settings را باز کن`, then asked `«برگشت» رو انجام بدم؟ بگو آره یا نه.`!
   - On `"همه صفحه‌ها رو ببند."` and `"همه رو ببند همه رو ببند همه رو ببند"` it ALSO got stuck asking `«برگشت» رو انجام بدم؟ بگو آره یا نه.`!
   - Fix BOTH parts:
     a) **Never allow confirmation prompts on harmless navigation/UI actions** (`back`, `home`, `recents`, `open_app`, `open_settings_page`, `read_screen`, `scroll`, `swipe`, `wait`, `tap_text`, `type_text`, `submit`, `clear_text`) even if the LLM emits `confirm_before: true`. Enforce this in both `server/lib/validate.js` and `Guard.kt` (`confirmRisky` must ONLY guard genuinely risky/irreversible actions like `call`, `send_sms`, `send_whatsapp`, `whatsapp_call`, `send_email`, `delete_file`, `install_apk`, `instagram_post`, `instagram_dm`, `x_post`, etc.).
     b) **Investigate why the planner/step model (`PLAN_PROVIDER=openai` / `STEP_PROVIDER=nvidia`) emitted `back` after `open_app("Settings")` and on `"همه صفحه‌ها رو ببند"`**:
        - Check `AppResolver` / `open_app("Settings")` so it reliably launches Android's `com.android.settings` (NOT Jarvis's own Settings activity!).
        - Support closing all recent apps cleanly (`recents` followed by finding/tapping One UI's `"Close all"` / `"بستن همه"` / `"پاک کردن همه"`, or dedicated reliable action/flow) so `"همه صفحه‌ها رو ببند"` actually closes all apps instead of hallucinating `back`.
2. **Missing Voice Barge-In While Jarvis Speaks**:
   - Right now, when Jarvis is talking (TTS playing), if I start speaking, Jarvis does NOT cut off its voice and listen to me.
   - Implement real barge-in in `VoiceAssistantService.kt` / `Speaker.kt` / `AudioCapture.kt`: monitor microphone input (using `AcousticEchoCanceler` / calibrated barge-in threshold above speaker tail) while `Speaker` is playing so real user speech immediately calls `speaker.stop()` and transitions straight into capturing my utterance (without breaking `:core` tests like `BargeInIndependentTest` and `ListeningV33Test`).
3. **Slow End-to-End Latency**:
   - Voice turns + task execution + TTS feel way too slow. Audit the full latency path: `AudioCapture` end-silence window, `/api/converse`, `/api/plan` routing (`PLAN_PROVIDER=openai` `claude-sonnet-5@default` vs `STEP_PROVIDER=nvidia` vs `gemini`), and `/api/tts` (`api/tts.py`), and optimize simple commands (e.g., direct/fast path or fast model for simple 1-step commands like opening apps/settings, reducing unnecessary extra verification round trips or TTS delays where safe).
4. **Verify Everything Cleanly**:
   - Audit whether commit `0037797` and v3.5 actually work cohesively or have regressions in `VoiceAssistantService`, `JarvisSession`, `StatusOverlay`, `JarvisAvatarView`, and `server/`.
   - Fix all issues, run `(cd server && npm test)` and `./android/gradlew -p android :core:test :app:testDebugUnitTest :app:assembleDebug` locally (or confirm clean build), and verify no regressions.
