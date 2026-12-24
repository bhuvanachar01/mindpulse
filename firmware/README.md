# Firmware

ESP32-S3 firmware that reads ECG from an ADS1292R and GSR through an ADS1115, then streams both over USB serial and Bluetooth LE.

| Path | Contents |
|---|---|
| `aimh_esp32s3_acq/` | Arduino sketch |
| `protocol/` | BLE protocol specification and test vectors |
| `tools/` | Python and PowerShell tools for bench testing |

- **Build and upload:** [Setup guide](../docs/SETUP.md)
- **Wiring and safety:** [Hardware and safety](../docs/HARDWARE.md)

Every pin and register value is in `aimh_esp32s3_acq/aimh_config.h`. Bluetooth is off by default: set `AIMH_ENABLE_BLE` to `1` to use the app.

Run the protocol tests (Python 3, no packages needed):

```bash
cd firmware/tools
python -m unittest test_aimh_ble_protocol
```
