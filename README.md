# chillmate

ESP32 hub for Xiaomi Mijia BLE sensors. It listens to thermometers and to a
Body Composition Scale S400, and forwards every reading three ways: MQTT, HTTP
POST, and a Prometheus `/metrics` endpoint.

## Layout

| Folder | What it holds | Status |
| --- | --- | --- |
| [`firmware/`](firmware/README.md) | PlatformIO project for the hub | working |
| [`cad/`](cad/README.md) | 3D model of the case for the board and its antenna | design proposal, not printed |

To flash a hub, follow [`firmware/README.md`](firmware/README.md).

## Hardware

VCC-GND YD-ESP32-23 V1.3 board with an ESP32-S3 N16R8 module. No wiring: the
hub uses only the radio.
