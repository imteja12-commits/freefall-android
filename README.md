# Freefall for Android

Minimal, accessibility-based live mobile AI assistant for Android 11+ (`minSdk 30`, `targetSdk 37`, `arm64-v8a`), built in pure Kotlin with Jetpack Compose, Material 3, and plain `WindowManager` overlays.

Preserves MIT licensing and behavioral architecture from Freefall ([`LICENSE`](LICENSE)).

## What's New in v0.3.0

- **Freefall Brand & Skyfall Blue Identity** — restored **Freefall** naming across the app, notifications, and overlays, paired with a minimal Skyfall Blue adaptive app icon (`#061428`–`#0D2C54` backdrop with `#38BDF8` / `#0EA5E9` chevrons) and cohesive Skyfall Blue Light/Dark theme.
- **Fixed Command Button & Zero-Clip Actions** — matched rounded-rect `Run` and `Hold to Talk` composer buttons with single-line non-clipping text (and automatic full-width stacking at large accessibility font scales), plus refined floating command bar actions.
- **Groq + Model Picker + Live Model Discovery** — native **Groq** preset (`https://api.groq.com/openai/v1`), curated presets for **Gemini**, **Groq**, **OpenAI**, and **Anthropic**, live `/models` fetching via your API key, custom model ID support, and explicit Save / Update / Remove key controls in Android Keystore AES-256-GCM.
- **Skydive-Inspired Live Mode & Exact-Time Routines** — continuous hands-free **Go Live** voice loop, floating quick-command bubble overlay, and alarm-style scheduled routines backed by Android `AlarmManager`.

## Build & Verify

```bash
# Unit & Robolectric Compose tests
./gradlew :app:testDebugUnitTest --no-daemon

# Debug & release builds (R8 full mode + resource shrinking + Baseline Profile)
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :baselineprofile:assembleBenchmark :app:assembleRelease --no-daemon
```

> **Note:** On-device instrumented tests (`FixtureAgentInstrumentedTest`), live `AccessibilityService` verification, `BaselineProfileGenerator`, `StartupBenchmarks`, speech recognition, exact-alarm firing on real hardware, and 4 GB memory/latency soak tests require a physical `arm64-v8a` Android 11+ phone or a KVM-enabled Android host.

## License

MIT License — see [`LICENSE`](LICENSE).
