# Freefall for Android

Lightweight accessibility-based mobile AI assistant for Android 11+ (`minSdk 30`, `targetSdk 37`, `arm64-v8a`), built in Kotlin with Jetpack Compose, Material 3, and plain `WindowManager` overlays.

Inspired by and compatible with the MIT-licensed Freefall behavioral architecture ([`LICENSE`](LICENSE)).

## Highlights

- **Single Kotlin process** — zero Python runtime, WebView, Firebase, or analytics SDKs.
- **Accessibility-first screen understanding** — extracts a redacted, 120-row element table with `norm1000` coordinates and falls back to `AccessibilityService.takeScreenshot()` only when needed.
- **Instant offline commands** — fast local execution (`open`, `scroll`, `back`, `home`, `recents`, `notifications`, literal `tap`/`type`, `torch`, `volume`) without an LLM call.
- **BYO Model Providers** — streaming SSE adapters for Gemini, OpenAI-compatible endpoints, and Anthropic, plus a deterministic `FAKE_DEMO` mode.
- **Safety gate & floating overlay** — password-field redaction, banking/admin app blocklist, confirm cards for risky actions, double-press Volume Down emergency stop, Quick Settings tile, and Android Keystore AES-256-GCM key storage.
- **Three-screen Compose UI** — Home, Settings, and Setup (with explicit Accessibility Service disclosure).

## Build & Verify

```bash
# Unit & Robolectric Compose tests
./gradlew :app:testDebugUnitTest --no-daemon

# Debug & release builds (R8 full mode + resource shrinking + Baseline Profile)
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :baselineprofile:assembleBenchmark :app:assembleRelease --no-daemon
```

> **Note:** On-device instrumented tests (`FixtureAgentInstrumentedTest`), live `AccessibilityService` verification, `BaselineProfileGenerator`, `StartupBenchmarks`, speech recognition, and 4 GB memory/latency soak tests require a physical `arm64-v8a` Android 11+ phone or a KVM-enabled Android host.

## License

MIT License — see [`LICENSE`](LICENSE).
