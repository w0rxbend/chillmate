# chillmate

ESP32 hub for Xiaomi Mijia BLE temperature and humidity sensors. It listens
passively to the sensors' advertisements and forwards every reading three ways:
MQTT, HTTP POST, and a Prometheus `/metrics` endpoint.

Built for the LYWSD03MMC (Mi Temperature and Humidity Monitor 2) on stock
firmware. The unencrypted LYWSDCGQ works too.

## Hardware

VCC-GND YD-ESP32-23 V1.3 board with an ESP32-S3 N16R8 module. No wiring: the
hub uses only the radio. Connect the USB-C port marked `COM` on the back of
the board. That port carries both upload and the serial log.

## Quick start

1. `cp include/config.example.h include/config.h`
2. Edit `include/config.h`: Wi-Fi, MQTT URI, POST URL, and one line per sensor.
3. Plug in the `COM` port, then `pio run -t upload`
4. `pio device monitor` and note the address in the `Wi-Fi up` line.
5. Open `http://<address>/metrics`.

`config.h` is git-ignored. It holds the Wi-Fi password and the bindkeys.

## Get the MAC and bindkey

Stock LYWSD03MMC firmware encrypts its readings. Each sensor has its own
16-byte bindkey, created when the sensor is paired in Mi Home.

1. Pair the sensor in the Mi Home app.
2. Run [Xiaomi Cloud Tokens Extractor](https://github.com/PiotrMachowski/Xiaomi-cloud-tokens-extractor)
   and log in with the same Mi account.
3. Copy the sensor's `MAC` and `BLE KEY` into the `SENSORS` table.

Pairing a sensor again creates a new bindkey. The old one stops working.

## Outputs

One JSON document per new reading. A quantity the sensor has not sent yet is
`null`: stock firmware sends temperature and humidity in separate frames.

```json
{"name":"living-room","mac":"A4:C1:38:02:83:F4","temperature":23.4,"humidity":46.7,"battery":87,"rssi":-70}
```

| Output | Where | Off when |
| --- | --- | --- |
| MQTT | topic `<MQTT_TOPIC_PREFIX>/<name>`, QoS 0, retained | `MQTT_URI` is `""` |
| HTTP POST | `POST_URL`, `Content-Type: application/json` | `POST_URL` is `""` |
| Prometheus | `GET /metrics` on port 80 | always on |

Units: temperature in °C, humidity and battery in %, rssi in dBm.

Metrics, each labelled with `name` and `mac`:

- `mijia_temperature_celsius`
- `mijia_humidity_percent`
- `mijia_battery_percent`
- `mijia_rssi_dbm`
- `mijia_reading_age_seconds`: alert on this to catch a dead sensor. The other
  gauges keep their last value.

## Commands

| Command | What it does |
| --- | --- |
| `pio test -e native` | Host tests for the decoder, config parsing and output formats |
| `pio run` | Build the firmware for the YD-ESP32-S3 board |
| `pio run -t upload` | Build and flash |
| `pio device monitor` | Serial log at 115200 baud |

The host tests link OpenSSL (`-lcrypto`) in place of the firmware's mbedTLS.

## How it works

```
BLE task: advertisement -> MAC in SENSORS? -> queue
loop():   queue -> MiBeacon decode (AES-CCM) -> merge into sensor state
                -> MQTT publish, HTTP POST
          GET /metrics -> current state of every sensor
```

| File | Role |
| --- | --- |
| `src/main.cpp` | Wiring: Wi-Fi, BLE scan, queue, the three outputs |
| `src/MiBeacon.*` | MiBeacon frame decoder, no hardware dependency |
| `src/MiBeaconCipher.*` | AES-128-CCM through mbedTLS |
| `src/SensorConfig.*` | Validates the `SENSORS` table at boot |
| `src/Report.*` | JSON and Prometheus text |

The decoder is checked against frames from the
[xiaomi-ble](https://github.com/Bluetooth-Devices/xiaomi-ble) test suite.

## Limits

- Sensors flashed with pvvx or ATC custom firmware are not decoded. Those use
  different advertisement formats.
- A sensor with a bindkey must send encrypted frames. Clear frames under its
  MAC are refused, because anyone in radio range can send them.
- A recorded encrypted frame can be replayed. The hub does not detect that.
- `/metrics` has no authentication. Keep the hub on a trusted network.
- An `https://` `POST_URL` works, but the server certificate is not verified.
- A bad `SENSORS` line stops the hub at boot and repeats the reason on serial.
