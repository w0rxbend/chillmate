# chillmate firmware

ESP32 hub for Xiaomi Mijia BLE temperature and humidity sensors. It listens
passively to the sensors' advertisements and forwards every reading three ways:
MQTT, HTTP POST, and a Prometheus `/metrics` endpoint.

Built for the LYWSD03MMC (Mi Temperature and Humidity Monitor 2) on stock
firmware. The unencrypted LYWSDCGQ works too. The hub also reads the weight
from a Xiaomi Body Composition Scale S400 (MJTZC01YM).

## Hardware

The board is described in the [repo overview](../README.md#hardware). Connect
the USB-C port marked `COM` on the back of the board. That port carries both
upload and the serial log.

## Quick start

Run every command from this `firmware/` folder.

1. `cp include/config.example.h include/config.h`
2. Edit `include/config.h`: Wi-Fi, MQTT URI, POST URL.
3. Plug in the `COM` port, then `pio run -t upload && pio device monitor`.
4. Add each sensor from the `not in SENSORS` log lines to `SENSORS`, with its
   bindkey (see below). Upload again.
5. Open the `http://<address>/metrics` URL from the `Wi-Fi up` log line.

`config.h` is git-ignored. It holds the Wi-Fi password and the bindkeys.

## Find your sensors

The hub prints every Xiaomi device it hears that is not in `SENSORS`, once:

```
not in SENSORS: LYWSD03MMC (product 0x055B) a4:c1:38:12:34:56, encrypted readings, needs its bindkey
```

## Get the bindkey

A stock LYWSD03MMC broadcasts to everyone, but it encrypts the readings inside
its broadcasts. Each sensor has its own 16-byte bindkey, created when the
sensor is paired in Mi Home.

1. Pair the sensor in the Mi Home app.
2. Run [Xiaomi Cloud Tokens Extractor](https://github.com/PiotrMachowski/Xiaomi-cloud-tokens-extractor)
   and log in with the same Mi account.
3. Copy the sensor's `BLE KEY` into its `SENSORS` line.

Pairing a sensor again creates a new bindkey. The old one stops working.

## Scale

The Body Composition Scale S400 goes into `SENSORS` like a thermometer: its
MAC and its `BLE KEY`. It sends a weight only after a weigh-in, so its reading
age grows in between. The last weight stays in `/metrics` and in the retained
MQTT message.

Not decoded: heart rate, impedance and the Mi Home profile. Everyone who uses
the scale lands in the same `weight` series.

## Outputs

One JSON document per new reading. A quantity the sensor has not sent yet is
`null`: stock firmware sends temperature and humidity in separate frames. A
quantity the device never sends stays `null`, such as `weight` for a
thermometer.

```json
{"name":"living-room","mac":"A4:C1:38:02:83:F4","temperature":23.4,"humidity":46.7,"battery":87,"weight":null,"rssi":-70}
```

| Output | Where | Off when |
| --- | --- | --- |
| MQTT | topic `<MQTT_TOPIC_PREFIX>/<name>`, QoS 0, retained | `MQTT_URI` is `""` |
| HTTP POST | `POST_URL`, `Content-Type: application/json` | `POST_URL` is `""` |
| Prometheus | `GET /metrics` on port 80 | always on |

Units: temperature in °C, humidity and battery in %, weight in kg, rssi in dBm.

Metrics, each labelled with `name` and `mac`:

| Metric | Value |
| --- | --- |
| `mijia_temperature_celsius` | last temperature |
| `mijia_humidity_percent` | last relative humidity |
| `mijia_battery_percent` | last battery level |
| `mijia_weight_kilograms` | last weight from a scale |
| `mijia_rssi_dbm` | signal strength of the last valid frame |
| `mijia_reading_age_seconds` | seconds since the last valid frame |

Alert on `mijia_reading_age_seconds` to catch a dead sensor. The other gauges
keep their last value.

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
- MQTT readings are not queued. While the broker is unreachable the hub logs
  each reading it drops. `/metrics` still serves the latest values.
- `/metrics` has no authentication. Keep the hub on a trusted network.
- An `https://` `POST_URL` works, but the server certificate is not verified.
- A sensor name keeps A-Z a-z 0-9 - _. Any other character becomes `_`, and
  a name is cut to 32 characters: `T&H-1` is published as `T_H-1`. Serial
  logs each name it changes at boot.
- A bad `SENSORS` line stops the hub at boot and repeats the reason on serial:
  an empty name, a bad MAC or bindkey, or two names that are the same once
  cleaned.

## See also

The repo map is the [root README](../README.md). How to build each part is
[docs/develop.html](../docs/develop.html).
