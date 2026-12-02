# Verification report — what I actually ran

Every command below was executed in this environment. Outputs are quoted as they
came back. Nothing here is a claim about a machine I did not have.

---

## 1. Server — fully verified

### Lint

```bash
cd server && npx eslint .
```

```
LINT_OK
```

Zero errors, zero warnings. Config: `eslint.config.js` (flat config, `@eslint/js`
recommended + `no-unused-vars` + `no-undef` with explicit Node globals).

### Tests

```bash
cd server && npm test
```

```
1..58
# tests 58
# pass 58
# fail 0
# duration_ms 1622.400102
```

58 tests across 7 files:

| File | What it proves |
|---|---|
| `actions.test.js` | The action table is internally consistent: every param has a type, every enum has values, no duplicate names, every high-risk action is in the confirm set. |
| `validate.test.js` | Unknown actions are dropped, missing required params reject the step, unknown params are dropped, numbers/booleans are coerced, `confirm_before` is forced on risky actions, an empty plan becomes `done` instead of looping. |
| `auth.test.js` | Constant-time compare, fail-closed when unset, wrong token rejected, rate limiter counts and resets. |
| `handler.test.js` | 401 without a token, 400 on empty utterance, 413 on oversize, 429 with `Retry-After`, 500 when the key is missing, 502 on provider failure, 504 on timeout, CORS closed by default, `X-Request-Id` on every response. |
| `gemini-schema.test.js` | **The Gemini schema contains no `additionalProperties`** — the API rejects that field, and this test is what caught it. |
| `parity.test.js` | **Reads `ActionSpec.kt` from the Android source** and fails if the server and device action lists differ by one name. |
| `session.test.js` | A real two-turn session through the real handler against a local server impersonating Gemini: asserts the continuation prompt actually carries the observation, and that the API key never appears in a response. |
| `step-shape.test.js` | Regression for the bug found during this run (see §3). |

### Bugs found and fixed by these tests

1. **`additionalProperties` in the Gemini `responseSchema`.** Gemini's API rejects
   it. The schema generator emitted it for every object. Fixed with a
   `toGeminiSchema()` converter that strips it; `gemini-schema.test.js` now guards it.
2. **`getProvider()` threw outside the try block**, so a misconfigured provider
   produced an unhandled rejection instead of a clean 500. Moved inside.
3. **Step mode discarded a valid step.** The step schema asks for a singular
   `step`, but models answer with a one-element `steps` array. The old code
   treated that as "nothing to do" and ended the task after the first action.
   Now both shapes are accepted; `step-shape.test.js` guards it.
4. **Provider import paths** were `./providers/gemini.js` from inside
   `lib/providers/`, which resolved to a non-existent path.

---

## 2. Android `:core` — fully verified

Pure Kotlin, no Android dependency, so it compiles and tests here for real.

```bash
cd android && ./gradlew :core:test
```

```
BUILD SUCCESSFUL
```

34 tests across 4 files:

| File | What it proves |
|---|---|
| `ProtocolTest.kt` | The exact JSON the server sends parses into `Plan`/`Step`. **Numeric and boolean params survive** — this is the v3 crash (`Map<String,String>`), and the test parses a real payload with `index: 2` and `confirm_before: true`. |
| `AgentLoopTest.kt` | The loop: executes a plan, **feeds the observation back into the next model call**, stops on `done`, stops on `needs_user`, stops at `maxIterations`, surfaces a failed step to the model so it can recover, and never calls the model again after finishing. |
| `GuardTest.kt` | Client-side safety: non-https rejected, `confirm_before` honoured, high-risk actions gated, `pause_for_user` always stops. |
| `ExecutorCoverageTest.kt` | **Parses `Executor.kt` and fails if any action in the vocabulary has no branch.** This is the drift guard on the device side. |

### Bugs found and fixed by these tests

5. **The loop made one extra model call after `done`.** The first version always
   re-planned once more, wasting a call and a second of latency on every task.
6. **A test asserted the wrong invariant.** It expected exactly one model call
   after a failure; the recovery `read_screen` legitimately makes two. The test
   was corrected to assert what actually matters (the failure is fed back), not
   the call count.

---

## 3. Android `:app` — NOT verified

```
⚠️  NOT COMPILED. NOT LINTED. NOT TESTED. NEVER RUN ON A DEVICE.
```

**Why:** this sandbox refuses to download the Android SDK. I tried:

```bash
curl -sL -o cmdtools.zip "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
```

→ blocked by environment policy. Without `platforms;android-35` and
`build-tools;35.0.0`, `:app:assembleDebug` cannot run, and neither can
`:app:lintDebug` or `:app:testDebugUnitTest`.

**What this means concretely:**

- The `:app` sources have **never been through a compiler**. Expect one or two
  small errors on your first build — a missing import, an experimental-API
  annotation. That is normal for ~4,000 lines that could not be compiler-checked.
- The two test files in `app/src/test/` (`BridgeClientTest.kt` with
  MockWebServer, `SessionFlowTest.kt`) are **written but never executed**.
- No claim in this project about on-device behaviour is verified.

**What I did instead, to reduce the risk:**

- Kept every piece of logic that *can* be pure Kotlin in `:core`, where it is
  compiled and tested. The `:app` module is mostly thin Android glue.
- Reviewed the `:app` sources by hand for the failure modes the reports named,
  and fixed three that would have crashed at runtime:
  - `RingtoneManager.setActualDefaultRingtoneUri` is `@SystemApi` and throws for
    normal apps → replaced with a `ContentResolver` insert into `Settings.System`.
  - `FileProvider.getUriForFile` was called with the wrong authority → now uses
    `${applicationId}.fileprovider`, matching the manifest.
  - `TileService` used `startActivityAndCollapse(Intent)` (API 34+) → now uses
    the `PendingIntent` overload with a version check.

---

## 4. Reproducing all of this yourself

```bash
# Server
cd server && npm install && npx eslint . && npm test

# Android core (needs JDK 17 only, no Android SDK)
cd android && ./gradlew :core:test

# Android app (needs the Android SDK — this is the part I could not run)
cd android && ./gradlew :app:assembleDebug :app:lintDebug :app:testDebugUnitTest
```

---

## 5. Summary table

| | Built | Linted | Tested | Run on device |
|---|---|---|---|---|
| `server/` | ✅ | ✅ clean | ✅ 58/58 | n/a |
| `android/core` | ✅ | ✅ | ✅ 34/34 | n/a |
| `android/app` | ⚠️ no | ⚠️ no | ⚠️ no | ⚠️ no |
| APK | ❌ | — | — | — |

## v3.1.0 (2026-11-28)

Verified here (build machine + live server):
- Server: `npm test` 92/92 pass (new `test/stt.test.js`: audio validation, server-side VAD, one-call transcript+reply, goodbye, task), `eslint` clean.
- Live on https://jarvis-relay-azure.vercel.app: Persian WAVs generated by `/api/tts`, resampled to 16 kHz mono, sent to `/api/stt` and `/api/converse` (audio) → exact Persian transcripts and Persian replies in ~1.3–2.6 s; English audio → English reply; 1 s of noise → `empty:true` without a model call; no token → 401. Log: `out/live-tests-v3.1.txt`.
- Android: `:core:test` 52/52 (Endpointer, WAV, wake profile on real clips, accessibility id parsing, previous suites), `:app:testDebugUnitTest` 18/18 (incl. audio client), `:app:lintDebug` 0 errors, `assembleDebug` OK, signed with the same key as v3.0 (cert SHA-256 168d75a2…2c51), versionCode 8.

NOT verified on a real phone (no device here): the default-assistant registration and side-key overlay on One UI, microphone capture/end-pointing on the A15's mic, the per-app language switch, the accessibility status fix on the real device, the RecognitionService, and wake-word accuracy with Erfan's own voice.
