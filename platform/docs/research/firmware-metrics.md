# Firmware `/metrics`

`GET /metrics` on port 80 returns Prometheus text gauges. A scrape repeats the last stored value. It is not a new sensor event.

Sources: `firmware/src/Report.cpp`, `firmware/src/Report.h`, `firmware/src/main.cpp`, `firmware/src/Measurement.h`, `firmware/README.md`, `firmware/test/test_native/test_report.cpp`.

## Endpoint

| Item | Value |
| --- | --- |
| Method and path | `GET /metrics` |
| Port | 80 (`kMetricsPort` in `firmware/src/main.cpp`) |
| Status | 200 |
| Content type | `text/plain; version=0.0.4` |
| Authentication | none |

`serveMetrics` passes that content type as the second argument to `WebServer::send`. The call does not add a charset parameter. `startMetricsServer` registers only `/metrics` and runs from `setup()`. The README lists this output as always on. It cannot be turned off by an empty config string, unlike MQTT and HTTP POST.

`/metrics` has no authentication. `firmware/README.md` says to keep the hub on a trusted network. The handler does not check a credential.

## Text exposition

`toPrometheus` (`firmware/src/Report.cpp`) writes six families, in the order below. For each family it writes `# HELP <name> <help>`, then `# TYPE <name> gauge`, then one sample line per sensor that has a value for that family. `firmware/src/Report.h` says unknown quantities get no sample. A missing value skips that sample line only. HELP and TYPE are still written when a family has no samples. A sensor with no known quantities, no RSSI, and no age adds no sample lines, so its name does not appear. `test_prometheus_gives_a_silent_sensor_no_samples` checks that for the sensor named `attic`.

Every sample has two labels, `name` and `mac`, with no space after the comma:

```text
<name>{name="<sensor name>",mac="<sensor mac>"} <value>
```

There is no timestamp and no `# UNIT` line. Label values are copied in as-is. The formatter does not escape quotes.

Floats print with one decimal (`%.1f`): temperature, humidity, and weight. Integers print with `%lld` and no decimal point: battery, RSSI, and age. A negative float keeps its sign (`-10.0`).

| Metric | HELP | TYPE | Unit | Sample omitted when |
| --- | --- | --- | --- | --- |
| `mijia_temperature_celsius` | Last reported temperature. | gauge | °C | `temperatureCelsius` is empty |
| `mijia_humidity_percent` | Last reported relative humidity. | gauge | % relative humidity | `humidityPercent` is empty |
| `mijia_battery_percent` | Last reported battery level. | gauge | % | `batteryPercent` is empty |
| `mijia_weight_kilograms` | Last reported body weight. | gauge | kg | `weightKilograms` is empty |
| `mijia_rssi_dbm` | Signal strength of the last advertisement. | gauge | dBm | `rssiDbm` is empty |
| `mijia_reading_age_seconds` | Seconds since the last valid frame. | gauge | seconds | `ageSeconds` is empty |

Units are the ones in `firmware/README.md`. They live in the metric name. The exposition has no separate unit field. HELP text is the string in `kMetricFamilies`, including the final period.

`ageSeconds` is filled in `snapshotReadings` on each GET: uptime minus the time of the last valid frame. Until that frame exists, the age sample is omitted. RSSI is omitted until a valid frame sets it. A quantity the device has never sent stays omitted. A thermometer never gets a weight sample. Stock firmware can send temperature and humidity in different frames, so one of those samples can be missing until that frame has been merged.

## Quoted body

`test_prometheus_lists_one_sample_per_known_quantity` in `firmware/test/test_native/test_report.cpp` expects this body for one sensor (`name` `living-room`, `mac` `A4:C1:38:02:83:F4`). The test builds it from string literals. The body ends with a newline.

```text
# HELP mijia_temperature_celsius Last reported temperature.
# TYPE mijia_temperature_celsius gauge
mijia_temperature_celsius{name="living-room",mac="A4:C1:38:02:83:F4"} 23.4
# HELP mijia_humidity_percent Last reported relative humidity.
# TYPE mijia_humidity_percent gauge
mijia_humidity_percent{name="living-room",mac="A4:C1:38:02:83:F4"} 46.7
# HELP mijia_battery_percent Last reported battery level.
# TYPE mijia_battery_percent gauge
mijia_battery_percent{name="living-room",mac="A4:C1:38:02:83:F4"} 87
# HELP mijia_weight_kilograms Last reported body weight.
# TYPE mijia_weight_kilograms gauge
mijia_weight_kilograms{name="living-room",mac="A4:C1:38:02:83:F4"} 71.5
# HELP mijia_rssi_dbm Signal strength of the last advertisement.
# TYPE mijia_rssi_dbm gauge
mijia_rssi_dbm{name="living-room",mac="A4:C1:38:02:83:F4"} -70
# HELP mijia_reading_age_seconds Seconds since the last valid frame.
# TYPE mijia_reading_age_seconds gauge
mijia_reading_age_seconds{name="living-room",mac="A4:C1:38:02:83:F4"} 12
```

## Gauges repeat the last value

Gauges repeat the last value. They are not a new event on every scrape.

`Measurement::merge` keeps the previous quantity when a newer frame does not carry it. Temperature, humidity, battery, and weight stay at the last merged value until a later frame replaces that field. `snapshotReadings` copies that state on each GET. Scraping does not publish MQTT or HTTP, and it does not invent a reading.

`mijia_reading_age_seconds` is the printed number that changes between scrapes. Each GET recomputes it from the last valid frame's timestamp. The last-heard instant is what repeats. The printed age grows with uptime when no new frame arrives. The README says to alert on `mijia_reading_age_seconds` for a dead sensor, and that the other gauges keep their last value. A scale leaves its last weight in `/metrics` between weigh-ins.

A repeated frame counter still updates RSSI and the last-heard time, then returns without merging measurements or publishing JSON (`recordAdvert` in `firmware/src/main.cpp`). That is a new advertisement, not a scrape.

Checked against those sources. `pio test -e native` was not run, so this note quotes the test's expected string, not a captured HTTP response.
