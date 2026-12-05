# Architecture

The case is a design proposal. It is not printed. Hardware dimensions are not measured.

This page was read from the source. The server, Docker, a flash, Mill, and `chillmate-case validate` were not run. `PlatformServer.start` sets a port only. `127.0.0.1` in the design notes is not a socket this pass saw.

## Firmware

`firmware/` is the PlatformIO hub. It takes BLE advertisements for configured MAC addresses and decodes them. Each new reading can go to MQTT, to an HTTP POST, and to `GET /metrics`. MQTT stays off while `MQTT_URI` is empty. HTTP POST stays off while `POST_URL` is empty. File roles stay in the table in `firmware/README.md`.

## CAD

`cad/` is the case model: a shell, a base, and reference solids for the ESP32 PCB, the antenna, and the USB-C plug. In that folder, board means the PCB. The case is a design proposal. It is not printed. Hardware dimensions are not measured. Size notes and commands stay in `cad/README.md`.

## Platform API

`platform/api` is the Mill module `api`. `com.worxbend.chillmate.platform.Main` is the entry. `ApiDesign.design` binds `PlatformServer` and calls `start` on start. It binds `ReadingStore` to `TimescaleReadingStore`. It does not bind `HubScrapeLoop`.

`PlatformServer.start` calls `Http.server.withPort` and does not call `withHost`. It does not check a credential. `Main` passes `CHILLMATE_LISTEN_PORT`, default `8080`, only as that port. `platform/docs/design/backend.md` and `platform/docs/PLAN.md` say the documented Uni default bind is `127.0.0.1` while `withHost` stays unset. `platform/docs/design/api.md` under Access does not name that address. It says this service binds to a loopback interface, and that bind is the access boundary. This pass did not start the process. A non-loopback listen removes that boundary.

The API contract is [`platform/docs/design/openapi.yaml`](../../platform/docs/design/openapi.yaml). This page does not copy it.

### Live matcher

`matchPath` in `PlatformServer.scala` is the live matcher.

- `/v1/hubs` allows `GET, POST`.
- `/v1/hubs/{hub}` allows `GET, PATCH, DELETE`.
- `/v1/hubs/{hub}:scrape` allows `POST`.
- Sensors, one sensor, samples, one sample, scrapes, and one scrape allow `GET`.

Any other path is not found. `GET /uni/router.yaml` is in that set. `UniHttpTest` expects status `404` and `application/problem+json`.

`stamp` sets `Cache-Control` and `X-Request-Id`. It sets no ETag header. Heading Not in v1 in `platform/docs/design/api.md` says no OAuth and no API key, and no rate limit and no 429. The same heading says no schedule resource and no ETag.

### POST :scrape

A scrape is `POST /v1/hubs/{hub}:scrape` only. `scrapeHub` loads the hub and calls `ScrapeService.scrape`. There is no second scrape path.

`ApiDesign` binds `HubFetchGate.production` and `LatestExposition.open`. `ScrapeService` receives them. These Uni control types run on that call:

- `RateLimiter` on the per-hub gate. A refused permit is `ScrapeAttempt.Shed` and does not fetch.
- `CircuitBreaker` around the attempt. An open breaker is `ScrapeAttempt.Open`.
- `Retry` from `RetriableHubError.policy`, inside the breaker.
- `Cache` for the per-hub gate, and `Cache` again for the last successful exposition text.
- `Control.withResource` when `MetricsRead` reads a stream body, and again when `TimescaleReadingStore` opens the JDBC connection.
- `Fiber.onCancel` on that connection, so cancel closes it.

`MetricsRead.sync` uses `noRetry`. The gate `Retry` is the HTTP retry on this path.

`HubScrapeLoop` does not run here. `Main` and `ApiDesign` do not start it. Tests in `HubControlsTest` are the only constructors. The class comment treats the period as a chosen default until a schedule resource exists. That resource does not exist.

### On disk, not mounted

This type is in `platform/api` and is not bound by `ApiDesign` or `PlatformServer.start`:

- `HubScrapeLoop` uses `BackgroundTask` and `Fiber.parMap`. It is not started. `Fiber.onCancel` in the store is a different use, and that one does run on `:scrape`.

## Store

`platform/sql/schema.sql` is the schema. The tables are `hub`, `sensor`, `scrape`, `sample`, `idempotency_key`, and `page_cursor`. `scrape` and `sample` are hypertables. `platform/compose.yaml` does not mount that file. This pass did not start the container and did not apply the schema.

## Web

`platform/web` is the Mill module `web`, package `com.worxbend.chillmate.platform.panel`. It serves two pages: `index.html`, the dashboard, and `tv.html`, a view-only TV screen. Both need JavaScript. They only GET hubs, each hub's sensors, and sensor samples. There is no login. Charts are hand-drawn SVG, with no chart package. The API matcher does not serve this HTML; the Vite dev server forwards `/v1` and passes GET only. `PlatformServer` sets no CORS header. `platform/docs/design/api.md` says a browser page on another origin cannot call this API.

## dash

`platform/dash` is the Mill module `dash`. It holds one screen of hubs, sensors, and the latest gauges.

`dashUni` and `dashGlyphora` both draw that screen. The HTTP read and the text layout live here so neither terminal toolkit depends on the other, and neither depends on the API module. There is no `main`.

`ApiClient.load` calls `GET /v1/hubs` and then `GET /v1/{hub}/sensors`. The page size is 100. A further page is not fetched. The screen says `more pages were not loaded`. The client does not retry. Connect timeout is 5 seconds. Read timeout is 10 seconds. The default origin is `http://127.0.0.1:8080`. The folder note is [`platform/dash/README.md`](../../platform/dash/README.md).

## dashUni

`platform/dashUni` depends on `dash`. `UniDash` is a Uni launcher. It loads the screen through `ApiClient`. From `platform/`, run `./mill -j 1 dashUni.run -- http://127.0.0.1:8080`. An empty argument list uses that origin. `q` quits. `r` reloads. The client calls `GET /v1` only. The folder note is [`platform/dashUni/README.md`](../../platform/dashUni/README.md).

## dashGlyphora

`platform/dashGlyphora` depends on `dash`. `GlyphDash` is a full-screen dashboard. The dependency is `com.worxbend::tui-dsl:0.20.0`. From `platform/`, run `./mill -j 1 dashGlyphora.run -- http://127.0.0.1:8080`. An empty argument list uses that origin. `q` quits. `r` reloads off the render thread. The client calls `GET /v1` only. The folder note is [`platform/dashGlyphora/README.md`](../../platform/dashGlyphora/README.md).
