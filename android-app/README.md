# Android app

The Mindpulse app connects to the sensor board, shows live ECG and GSR, records sessions, and runs the stress model on the phone.

- **Minimum version:** Android 8.0 (API 26)
- **Built with:** Kotlin, Jetpack Compose, Hilt, coroutines

```bash
./gradlew testDebugUnitTest   # unit tests
./gradlew assembleDebug       # debug installer
```

## Structure

| Package | Responsibility |
|---|---|
| `presentation/` | Screens and view models |
| `domain/` | Models, repository interfaces and use cases |
| `data/` | Bluetooth, simulator, recording, export and optional cloud upload |
| `inference/` | ECG filtering, heart rate and the CNN-BiLSTM model |

More detail is in [`docs/`](docs). Cloud upload stays off until you add your own `google-services.json`: see [Firebase setup](docs/FIREBASE_SETUP.md).
