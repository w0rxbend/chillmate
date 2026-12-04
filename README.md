# chillmate

1. Flash a hub from [`firmware/README.md`](firmware/README.md).
2. Read sensors from [`docs/use.html`](docs/use.html).
3. Start the API from [`docs/deploy.html`](docs/deploy.html).
4. Build each part from [`docs/develop.html`](docs/develop.html).
5. Open the case preview in [`docs/device.html`](docs/device.html).

ESP32 hub for Xiaomi Mijia BLE sensors. It listens to thermometers and to a
Body Composition Scale S400. Each new reading can go to MQTT, to an HTTP POST,
and to Prometheus `GET /metrics` on port 80. MQTT stays off while `MQTT_URI`
is empty. HTTP POST stays off while `POST_URL` is empty. The example in
`firmware/include/config.example.h` leaves both empty. The metrics server
always starts.

The case is a design proposal. It is not printed. Hardware dimensions are not
measured.

## Layout

| Folder | What it holds | Status |
| --- | --- | --- |
| [`firmware/`](firmware/README.md) | PlatformIO project for the hub | working |
| [`cad/`](cad/README.md) | Flat puck case for the board and its antenna | design proposal, not printed |
| [`platform/`](platform/README.md) | Readings store and the screens that call it. Mill module `board` is the shared terminal screen, not the ESP32. | source is in the tree; `HubScrapeLoop` is not started |
| [`docs/`](docs/README.md) | User notes, developer notes, and the static HTML | live at <https://w0rxbend.github.io/chillmate/> |
| Microsite pages | [`use`](docs/use.html), [`deploy`](docs/deploy.html), [`develop`](docs/develop.html), [`device`](docs/device.html) | same site |

`PlatformServer.start` sets a port and does not set a host. It does not check a
credential. `CHILLMATE_LISTEN_PORT` defaults to 8080. Design notes say the Uni
default bind is `127.0.0.1`. A scrape is `POST /v1/hubs/{hub}:scrape` only.
`GET /uni/router.yaml` is 404.

The workflow file uploads `docs/` on a push to `main` that changes `docs/**`
or `.github/workflows/pages.yml`, and on `workflow_dispatch`. The configure
step turns Pages on for Actions. The site is
<https://w0rxbend.github.io/chillmate/>.

## Hardware

VCC-GND YD-ESP32-23 V1.3 board with an ESP32-S3 N16R8 module. No wiring: the
hub uses only the radio.
