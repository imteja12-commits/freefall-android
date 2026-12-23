# Skyfall (Freefall for Android)

Minimal, accessibility-based live mobile AI assistant for Android 11+ (`minSdk 30`, `targetSdk 37`, `arm64-v8a`), built in pure Kotlin with Jetpack Compose, Material 3, and plain `WindowManager` overlays.

Preserves MIT licensing and behavioral architecture from Freefall ([`LICENSE`](LICENSE)).

## What's New in v0.2.0

- **Minimal Skyfall Icon & Breathable Material 3 UI** — matte obsidian + `#FF6233` Skyfall adaptive icon (plus monochrome themed layer), crisp vector tab icons, `FlowRow` wrapping controls, and generous zero-overlap spacing across every screen and card.
- **Groq + Model Picker + Live Model Discovery** — native **Groq** preset (`https://api.groq.com/openai/v1`), curated presets for **Gemini**, **Groq**, **OpenAI**, and **Anthropic**, live `/models` fetching via your API key, custom model ID support, and explicit Save / Update / Remove controls in Android Keystore AES-256-GCM.
- **Skydive-Inspired Live Mode & Type-Anywhere** — continuous hands-free **Go Live** voice loop (auto-listen → act → brief spoken reply → listen again), spacious **Type & Do** command bar, and tapping the floating Skyfall bubble over any app opens a floating command bar to type or toggle Live without leaving your screen.
- **Exact-Time Scheduled Routines (Alarms)** — save routines with an exact hour/minute and repeat days (Once, Daily, Weekdays, or custom days), backed by Android `AlarmManager` with automatic reboot re-scheduling.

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
