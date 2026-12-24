# Mindpulse

**Mindpulse records ECG and skin-response (GSR) signals from a custom ESP32-S3 sensor board, streams them to an Android phone over Bluetooth Low Energy, and estimates stress on the phone with a neural network.** The model runs locally: no server is needed.

Final-year project at Malnad College of Engineering, Hassan, Karnataka.

![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)
![C++](https://img.shields.io/badge/C%2B%2B-00599C?style=flat-square&logo=cplusplus&logoColor=white)
![ESP32-S3](https://img.shields.io/badge/ESP32--S3-E7352C?style=flat-square&logo=espressif&logoColor=white)
![Bluetooth LE](https://img.shields.io/badge/Bluetooth%20LE-0082FC?style=flat-square&logo=bluetooth&logoColor=white)
![Firebase](https://img.shields.io/badge/Firebase-optional-DD2C00?style=flat-square&logo=firebase&logoColor=white)

> [!IMPORTANT]
> This is a student research prototype, not a medical device. It has not been validated on people and must not be used for diagnosis. Read [Hardware and safety](docs/HARDWARE.md) before connecting anything.

## Screenshots

<table>
<tr>
<td align="center" valign="top"><img src="docs/images/dashboard.png" width="298" alt="Dashboard showing stress level 6 of 10, heart rate 75 bpm and GSR 125.4 mV from the simulator"><br><b>Dashboard</b></td>
<td align="center" valign="top"><img src="docs/images/history.png" width="247" alt="History showing the average stress level and heart rate for a day of simulated data"><br><b>History</b></td>
</tr>
</table>

Both screens show the built-in simulator, not a person.

## How it works

```mermaid
flowchart LR
    E[ECG front end<br/>ADS1292R] -->|SPI| B[ESP32-S3 board]
    G[GSR sensor<br/>ADS1115] -->|I2C| B
    B -->|Bluetooth LE| A[Android app]
    A --> R[Lossless recording]
    A --> M[On-phone model]
    M --> L[Stress level 1 to 10]
    R --> X[CSV and checked export]
    R -.->|optional| F[Cloud Firestore]
```

1. The board samples ECG at 125 Hz and GSR at about 106 Hz, and timestamps every packet.
2. The app checks each packet for gaps, duplicates and bad data, and records what it receives.
3. After 60 seconds of clean ECG, a CNN-BiLSTM estimates how closely the signal resembles a stress task. It updates every 30 seconds.
4. **Stop and save** writes the recording to the phone as CSV files and a checksummed export.

## Highlights

- **Neural network in plain Kotlin.** The model needs no TensorFlow Lite or PyTorch runtime. Tests check that its output matches PyTorch to within 0.0001.
- **A versioned Bluetooth protocol.** The firmware, the app and a Python reference share the same test vectors, so all three read each packet identically.
- **Careful data handling.** Lost samples are counted and marked, never filled in, and the model refuses windows that contain them.
- **One-tap study session.** The app times Baseline, Stress task and Recovery for 2 min 10 s each, labels them in the recording, then stops and saves by itself.
- **Runs without hardware.** A built-in simulator streams artificial signals, so you can try the app without the board.
- **Private by default.** Recordings stay on the phone unless you set up your own Firebase project.

## Repository layout

| Folder | Contents |
|---|---|
| [`android-app/`](android-app) | Android app: Kotlin, Jetpack Compose, Hilt, coroutines |
| [`firmware/`](firmware) | ESP32-S3 firmware, BLE protocol specification and bench tools |
| [`docs/`](docs) | Setup, hardware and safety guides |

## Quick start

**Try the app without hardware**

1. Open `android-app/` in Android Studio and run it on a phone or emulator with Android 8.0 or newer.
2. Sign in with any email and password. This is a demo screen, so nothing is checked or sent.
3. Tap the gear icon and choose **Simulated device**. Then tap **Scan**, **Connect** and **Start ECG + GSR**.

**Use the real board:** follow the [setup guide](docs/SETUP.md).

## The stress model

| | |
|---|---|
| Input | 60 seconds of single-lead ECG at 125 Hz |
| Architecture | 3 convolution blocks, a bidirectional LSTM and a small classifier |
| Training data | MultiPhysio-HRC |
| Output | Similarity to a stress-task recording, shown as a level from 1 to 10 |

| Test | Balanced accuracy | ROC AUC |
|---|---|---|
| Held-out MultiPhysio-HRC participants (5 people, 124 windows) | 65.9% | 0.763 |
| WESAD, a separate dataset (1,231 windows) | 74.5% | 0.857 |

These are modest results from small public datasets. They show that the pipeline works, not that it can measure how stressed someone feels.

## Current limitations

- The model has not been validated on ECG recorded with this board.
- GSR is shown as a raw voltage, not as skin conductance.
- The ECG chip's respiration channel is unverified and is not used.
- The Bluetooth link has no pairing or encryption yet.

## Documentation

- [Setup guide](docs/SETUP.md)
- [Hardware and safety](docs/HARDWARE.md)
- [BLE protocol](firmware/protocol/AIMH_BLE_PROTOCOL_v1.md)
- [Export format](android-app/docs/ECG_EXPORT_FORMAT.md)
- [Recording and sessions](android-app/docs/RECORDING_AND_SESSIONS.md)
- [Firebase upload](android-app/docs/FIREBASE_SETUP.md)

## Team

| Member | Contribution |
|---|---|
| [Bhuvan H S](https://github.com/bhuvanachar01) | Built the Android app |
| Teena Raj | Team member |
| Nikshepa D M | Team member |
| Pavan S | Team member |

**Under the guidance of** Dr. C. M. Naveen Kumar and Dr. Gowri Shankar M.

## Credits

- **MultiPhysio-HRC** by Bussolan et al., used to train the model under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/): [dataset](https://doi.org/10.5281/zenodo.18668043), [paper](https://doi.org/10.3390/robotics14120184).
- **WESAD** by Schmidt et al. (ICMI 2018), used only for evaluation.
- **ProtoCentral** ADS1292R library and schematics, used as a reference for the ECG driver.

No participant recordings are included in this repository. The ECG used in the tests is synthetic, apart from one window of the sensor chip's own test signal.
