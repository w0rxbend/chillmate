# Use

Flash from `firmware/`, then open the `/metrics` URL in the `Wi-Fi up` log.

The case is a design proposal. It is not printed. Hardware dimensions are not measured.

The commands below are copied from the repo. This pass did not flash a board and did not run Mill.

## What the hub does

The firmware is an ESP32 hub for Xiaomi Mijia BLE sensors. It listens to advertisements. Each new reading can go to MQTT, to an HTTP POST, and to Prometheus `GET /metrics`. MQTT stays off while `MQTT_URI` is empty. HTTP POST stays off while `POST_URL` is empty.

`firmware/README.md` names three products: stock LYWSD03MMC, unencrypted LYWSDCGQ, and the Body Composition Scale S400 (MJTZC01YM). `modelName` in `firmware/src/MiBeacon.cpp` returns `LYWSDCGQ` for `0x01AA`, `LYWSD03MMC` for `0x055B`, `MJTZC01YM` for `0x3BD5`, and `unknown model` otherwise.

One JSON document goes out per new reading. A missing quantity is `null`.

```json
{"name":"living-room","mac":"A4:C1:38:02:83:F4","temperature":23.4,"humidity":46.7,"battery":87,"weight":null,"rssi":-70}
```

Units in `firmware/README.md`: temperature °C, humidity and battery percent, weight kg, rssi dBm.

| Output | Where | Off when |
| --- | --- | --- |
| MQTT | `<MQTT_TOPIC_PREFIX>/<name>`, QoS 0, retained. The example prefix is `mijia`. | `MQTT_URI` is `""` |
| HTTP POST | `POST_URL`, `Content-Type: application/json` | `POST_URL` is `""` |
| Prometheus | `GET /metrics` on port 80 | always on |

Six gauges, labels `name` and `mac`:

| Metric | Value |
| --- | --- |
| `mijia_temperature_celsius` | last temperature |
| `mijia_humidity_percent` | last relative humidity |
| `mijia_battery_percent` | last battery level |
| `mijia_weight_kilograms` | last weight from a scale |
| `mijia_rssi_dbm` | signal strength of the last valid frame |
| `mijia_reading_age_seconds` | seconds since the last valid frame |

The other gauges keep their last value. Alert on `mijia_reading_age_seconds` for a dead sensor. A scale sends weight only after a weigh-in, so its age grows between weigh-ins. The last weight stays in `/metrics` and in the retained MQTT message.

Limits from `firmware/README.md`:

- Custom pvvx or ATC firmware is not decoded.
- A recorded encrypted frame can be replayed. The hub does not detect that.
- MQTT readings are not queued. Drops are logged. `/metrics` still serves the latest values.
- An `https://` POST URL does not verify the server certificate.
- `/metrics` has no authentication. Keep the hub on a trusted network.
- A sensor with a bindkey must send encrypted frames. Clear frames under its MAC are refused.
- A bad `SENSORS` line stops the hub at boot and repeats the reason on serial.

## Flash

Run these from `firmware/`. Source: `firmware/README.md` and `firmware/include/config.example.h`.

1. Copy `include/config.example.h` to `include/config.h`.
2. Set `WIFI_SSID`, `WIFI_PASSWORD`, `MQTT_URI`, and `POST_URL`. Empty `MQTT_URI` turns MQTT off. Empty `POST_URL` turns POST off.
3. Plug in the USB-C port marked `COM`. Then run `pio run -t upload`.
4. Open the serial log with `pio device monitor`. Baud is `115200` (`monitor_speed` in `firmware/platformio.ini`).
5. Add each sensor from the `not in SENSORS` log to `SENSORS`, with its bindkey from Mi Home. Upload again.

The README also shows upload and the monitor as one line: `pio run -t upload && pio device monitor`.

`config.h` is git-ignored. It holds the Wi-Fi password and the bindkeys.

Pair the sensor in Mi Home. Run Xiaomi Cloud Tokens Extractor with the same Mi account. Copy the sensor's `BLE KEY` into its `SENSORS` line. Pairing again creates a new bindkey. The old one stops working. A sensor that does not encrypt its frames uses `""` as the bindkey.

`firmware/platformio.ini` env is `yd-esp32-s3`. Board is `esp32-s3-devkitc-1`. Platform is `espressif32@6.7.0`. Framework is Arduino. The board comment names VCC-GND YD-ESP32-23 V1.3 and ESP32-S3 N16R8. PSRAM is unused. Serial and upload use the USB-C port marked `COM`.

## Open `/metrics`

1. Read the `Wi-Fi up` log line. It prints `http://<address>/metrics`.
2. Open that URL with `GET`.

The port constant is `kMetricsPort` in `firmware/src/main.cpp`. The value is `80`. The only `metricsServer.on` registration is `GET /metrics`. `serveMetrics` sends status `200` and content type `text/plain; version=0.0.4`, then the Prometheus text. `version=0.0.4` is that content type. It is not a firmware version. The handler checks no credential.

## Read the two TUIs

The shared screen is the Mill module `platform/dash`. The folder note is `platform/dash/README.md`.

Both screens read the platform with `GET` under `/v1` only. `ApiClient` sends `Request.get` and no other method. The calls are `GET /v1/hubs?page_size=100` and `GET /v1/{name}/sensors?page_size=100`. A list past that page is not fetched. The screen then says `more pages were not loaded`.

From `platform/`, the Mill objects are `dashUni` and `dashGlyphora` in `platform/build.mill`. These launch lines were not run:

```sh
./mill -j 1 dashUni.run
./mill -j 1 dashGlyphora.run
```

Empty args use `http://127.0.0.1:8080`. That string is `OriginChoice.DefaultOrigin`. It is the client default, not a socket this pass saw. Pass one origin argument to use another base. `UniDash` passes that argument as `base`. `GlyphDash` uses `OriginChoice.pick`.

`q` quits. `r` reloads. On the uni screen, `Q` and `R` do the same. The uni key line is `q quit    r reload`. The glyphora status bar uses the same two bindings. Reload on glyphora runs off the render thread.

The screen title is `chillmate`. A hub line is the hub name and its metrics URL. A sensor line is the display name and the MAC. Gauge labels are `temperature C`, `humidity %`, `battery %`, `weight kg`, `rssi dBm`, and `age s`.

Other lines from `DashText`: `reading hubs`, `no hubs stored`, `no sensors stored`, and `no gauges stored`. If the platform cannot be reached, the text is `The platform could not be reached.`

If uni has no TTY, it writes the screen once and does not wait for keys. If glyphora fails to start, it prints `glyphora: ` plus the error and exits `1`.

## Read the dashboard and the TV screen

Two pages in `platform/web`, both Scala.js with no chart package: rings and lines are hand-drawn SVG. `index.html` is the dashboard. `tv.html` is the view-only TV screen. Both need JavaScript and have no login.

`docker compose up -d` in `platform/` serves both pages with Vite and forwards `/v1` to the API. The forward passes `GET` only; any other method gets a 404. `PlatformServer.scala` sets no CORS header, so the pages must come from that same origin. [`platform/web/README.md`](../../platform/web/README.md) shows how to open the TV screen from another device on the LAN.

The pages only send `GET`. Paths from `PanelPaths`, each with `page_size=1000`, following `next_page_token`:

- `/v1/hubs`
- `/v1/hubs/{hub}/sensors`
- `/v1/hubs/{hub}/sensors/{sensor}/samples` with `metric`, `interval_start`, and `interval_end`

How to read the dashboard:

1. Read the header: the clock, the mean temperature and humidity across rooms, the warmest and coolest room, and how many sensors are live.
2. Read a room card. The large number is temperature in °C. The ring is humidity. The battery level is top right. The dot and its words say how recently the hub heard the sensor: Live up to 5 minutes, then the time since, then No signal after 30 minutes.
3. Read the line under it: the last 24 hours of temperature, with the low and the high.
4. Open a card for rings of temperature, humidity, battery, and signal, and a chart of one gauge over 1 hour, 24 hours, or 7 days. Hover the chart for one reading. Show as a table lists the same numbers.

The TV screen shows the clock, the same header figures, and the same cards. It takes no input. Both pages refresh rooms every minute and trends every five minutes. When a refresh fails, the status line says so and the last readings stay on screen.
