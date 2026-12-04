# Plan: Chillmate platform

Implementers follow this file. `platform/docs/design/openapi.yaml` is the wire contract. `platform/docs/design/api.md` is the same contract in sentences. If they disagree, the YAML wins. This plan amends that contract only where `platform/docs/design/api-review.md` gives a concrete fix. Apply every fix below. Do not implement `platform/docs/design/backend.md` where it conflicts with those fixes.

New code stays under `platform/`. Do not edit `firmware/` or `cad/`.

## Fixes that override the backend note

1. One scrape operation: `POST /v1/hubs/{hub}:scrape`. Do not register `@Endpoint(..., "/v1/hubs/:hub:scrape")`. Uni path templates treat `:param` as a segment (`https://wvlet.org/uni/http/server.md`, Path Parameters). Match `request.path` in the handler. The same page documents that match under Routing without annotations. Delete `GET /v1/gaugeSamples` and `GET /v1/scrapeResults`. They are not a second API.
2. The page token is not a timestamp. It is an opaque id for the full sort key. Samples sort by `(observed_at, metric, sample id)`. Scrapes sort by `(started_at, scrape id)`. Return every matching row once. Omit `next_page_token` on the last page. Never send `""`. Omitted `page_size` or `0` means 50. Above 1000 becomes 1000. Negative is `INVALID_ARGUMENT`.
3. One outbound policy. Connect 5 seconds. Read 10 seconds. One request. No second connection on a 3xx. Stop reading at 1048576 bytes and do not decode the rest. Do not cite the JDK `followRedirects` default. The HTTP client page documents no redirect setting (`https://wvlet.org/uni/http/client.md`). Read `JavaHttpChannel` in Uni `2026.4.3` before shipping the fetcher. If that class follows a 3xx, this client cannot implement `:scrape`. Stop.
4. `405` is a problem document. Send `Allow`, `Cache-Control: no-store`, and a problem `type` / `code` for method not allowed. Put `Cache-Control: no-store` on every problem response for a hub, sensor, scrape, or list. Idempotency replay stores status, `Content-Type`, and body together.
5. Store a repeated gauge as a new sample. Do not skip equal doubles. On success, `error_detail` is SQL `NULL`, not `""`. `error_detail` uses the problem-body ban: no stack, no SQL, no exception class, no raw exception message, no upstream body. The four `error_code` values map to the fixed sentences in Scraper rules. `Content-Type` is valid when it starts with `text/plain`. Do not require `version=0.0.4`. A known family sample line is stored when its `TYPE` line is missing.

Also from the review, and not optional: do not add a `parent` query. The parent is the path. Do not log page tokens, idempotency keys, or upstream bodies.

`platform/docs/design/frontend.md` says `api.md` does not exist. That line is stale. The page is one consumer. It does not define a resource, a field, a method, or a URI.

## Versions

Taken from `platform/docs/research/uni-http.md` and `platform/docs/research/uni-frontend.md`. Do not copy older numbers from Mill's examples (Scala `3.8.2` or `3.7.1`, Scala.js `1.20.2` or `1.19.0`, `scalajs-dom` `2.2.0`).

| Piece | Pin | Source |
| --- | --- | --- |
| Scala | `3.9.0` | Uni book 1.1 and the installation guide. Older compilers cannot read the TASTy. |
| JDK | 25 | Uni installation guide and Design Principles. The built-in `Http.server` needs JDK 24 or newer. |
| Uni | `org.wvlet.uni` `uni` `2026.4.3` | Installation guide and REST server quick start. |
| UniTest | `org.wvlet.uni` `uni-test` `2026.4.3` | UniTest quick start. JVM test module only. |
| Resolver | `https://repo.wvlet.org/maven2` | Installation guide. Maven Central's newest copy named there is `2026.1.41`. Central alone is the wrong pin. |
| Scala.js | `1.22.0` | `sbt-scalajs` version in Uni chapter 1. The javalib check in `uni-frontend.md` uses this version. |
| DOM | `org.scala-js` `scalajs-dom` `2.8.1` | Scala.js basic tutorial, as cited by `frontend.md`. |
| JDBC | `org.postgresql:postgresql:42.7.15` | Current Java 8 driver on `https://jdbc.postgresql.org/download/`. No floating tag. |
| Timescale image | `timescale/timescaledb-ha:pg18.7-ts2.32.2-oss` | `platform/docs/research/timescale.md`. Index digest `sha256:b9f4564beb6e231a8ba6cbf5e28c28cd97ccb6c8f38b18bc7467b961ace1261c`. |
| Mill | `1.4.1` | Release on Maven Central. `frontend.md` cites the Mill 1.4.1 Scala.js page. Not `2.0.0-M2`. |

Mill's checked-in launcher example in the local skill is `1.1.10`. This repo follows the design note and the `1.4.1` release instead. Do not install a global Mill and do not use a milestone.

JVM coordinate: `mvn"org.wvlet.uni::uni:2026.4.3"`. Scala.js coordinate: `mvn"org.wvlet.uni::uni::2026.4.3"` (Mill's extra colon, `https://mill-build.org/mill/scalalib/web-examples.html`). Same split for `uni-test` on the JVM. The web test does not use `uni-test`.

Not on any classpath: `uni-netty`, ZIO, Cats, an RPC router, a second JDBC pool, scalatags.

## Launcher

Working directory for every `./mill` command is `platform/`. The launcher is `platform/mill`, next to `platform/build.mill`.

Verify the checksum before the first run. Commit the script as executable. This is the install shape from the Mill launcher notes, with the `1.4.1` artifact:

```sh
cd platform
u=https://repo.maven.apache.org/maven2/com/lihaoyi/mill-dist/1.4.1/mill-dist-1.4.1-mill.sh
curl -fL "$u" -o mill.new
curl -fL "$u.sha1" -o mill.sha1
echo "$(cat mill.sha1)  mill.new" | sha1sum -c - && chmod +x mill.new && mv mill.new mill && rm mill.sha1
./mill --version
```

Pin the version only in the `build.mill` header. Do not also write `.mill-version`. Header keys are launcher settings. Module `jvmVersion` is a different scope. Here the header is enough, because Mill's default module JVM follows `mill-jvm-version`.

```text
//| mill-version: 1.4.1
//| mill-jvm-version: zulu:25
```

Do not set `mill-jvm-version: system`. Do not change the machine's global JDK.

`repositories` is the line the Uni installation guide prints for Mill. Put it on every module that resolves Uni:

```scala
def repositories = super.repositories() ++ Seq("https://repo.wvlet.org/maven2")
```

If Mill `1.4.1` rejects that definition, wrap it in the form shown for module tasks at `https://mill-build.org/mill/scalalib/module-config.html`. Do not point the resolver at Maven Central alone.

Mill flags go before the task selector. Task arguments go after. Quote selectors in zsh. `+` starts a new selector.

## Layout

```text
platform/
  mill
  build.mill
  compose.yaml
  sql/schema.sql
  api/src/                 # JVM sources
  api/test/src/            # JVM tests
  web/src/                 # Scala.js entry and decode types
  web/test/src/            # one Node decode test
  web/index.html
  web/main.js
  web/style.css
  web/vite.config.js
  web/fonts/               # Atkinson Hyperlegible regular, bold, and the license
```

Mill maps `object api extends ScalaModule` to `platform/api/src` and nested `object test` to `platform/api/test/src` (`https://mill-build.org/mill/scalalib/module-config.html`). `object web extends ScalaJSModule` maps the same way under `platform/web/`.

`build.mill` holds both modules. Do not use `package.mill.yaml` for `web`. The Mill 1.4.1 Scala.js yaml example has no `moduleKind` key. Set the task in Scala, as the wasm example on `https://mill-build.org/mill/scalalib/web-examples.html` does. Do not set `scalaJSUseWebAssembly` or `moduleSplitStyle`.

```scala
//| mill-version: 1.4.1
//| mill-jvm-version: zulu:25

package build

import mill.*, scalalib.*, scalajslib.*
import mill.scalajslib.api.ModuleKind

object api extends ScalaModule:
  def scalaVersion = "3.9.0"
  def repositories = super.repositories() ++ Seq("https://repo.wvlet.org/maven2")
  def mvnDeps = Seq(mvn"org.wvlet.uni::uni:2026.4.3")

  object test extends ScalaTests:
    def repositories = super.repositories() ++ Seq("https://repo.wvlet.org/maven2")
    def mvnDeps = super.mvnDeps() ++ Seq(mvn"org.wvlet.uni::uni-test:2026.4.3")
    def testFramework = "wvlet.uni.test.Framework"

object web extends ScalaJSModule:
  def scalaVersion = "3.9.0"
  def scalaJSVersion = "1.22.0"
  def moduleKind = ModuleKind.ESModule
  def repositories = super.repositories() ++ Seq("https://repo.wvlet.org/maven2")
  def mvnDeps = Seq(
    mvn"org.wvlet.uni::uni::2026.4.3",
    mvn"org.scala-js::scalajs-dom::2.8.1"
  )

  object test extends ScalaJSTests, TestModule.Utest:
    def utestVersion = "0.8.9"
```

Slice 2 adds `mvn"org.postgresql:postgresql:42.7.15"` to `api.mvnDeps` only. `web` has no `moduleDeps` on `api`. A JVM library on the Scala.js classpath is a failed build.

There is no `TestModule.UniTest` (`https://mill-build.org/mill/scalalib/testing.html`). The JVM test framework class is `wvlet.uni.test.Framework`. Keep the enclosing test module's dependency on `api`. Appending `super.mvnDeps()` matters if an override would drop Uni.

The web test trait is `TestModule.Utest` because that is the trait on the Mill Scala.js example. `utestVersion` `0.8.9` is the version on `https://mill-build.org/mill/scalalib/web-examples.html`. `uni-test` is documented for sbt, not for this Scala.js module. If `0.8.9` does not resolve for Scala `3.9.0`, stop and record the resolver error. Do not swap in an unstated version without writing it into `build.mill`.

`web` does not call `newSyncClient`. Node tests may run on Node. Browser code must not.

## Packages

JVM package root is `com.worxbend.chillmate.platform`. The Mill module name `api` is not a package segment.

| Package | Types |
| --- | --- |
| `com.worxbend.chillmate.platform` | `ApiDesign`, `Main` |
| `com.worxbend.chillmate.platform.domain` | Hub, sensor, sample, scrape records. No I/O. |
| `com.worxbend.chillmate.platform.parse` | `ExpositionParser`, `PrometheusTextParser` |
| `com.worxbend.chillmate.platform.http` | Path match, problem documents, list pages |
| `com.worxbend.chillmate.platform.scrape` | `MetricsFetcher`, `HubMetricsScraper` (slice 2) |
| `com.worxbend.chillmate.platform.store` | `ReadingStore`. In-memory in slice 1. JDBC in slice 2. |

Scala.js package is `com.worxbend.chillmate.platform.panel`. Decode types live there. They copy JSON names. They are not the resource definition. No shared JVM/JS module in these slices.

JSON object fields that `derives Weaver` are the wire names. The documented codec writes the Scala field name (`https://wvlet.org/uni/core/json.md`, the `User` example). Use `metrics_url`, `create_time`, `observed_at`, `error_code`. Do not add a rename annotation. The book notes do not show one. `` `type` `` is the problem member `type`.

If Weaver emits `null` or `""` for an absent `next_page_token`, `error_code`, `error_detail`, or `http_status`, do not use it for that value. The key must be absent. Build that object with the JSON tree (`toJSON`) so the key is left out. A test locks this.

## Wiring

`com.worxbend.chillmate.platform.ApiDesign.design` returns `wvlet.uni.design.Design`. Business code does not call `Design` to look up a service. Constructor arguments only (`https://wvlet.org/uni/core/design.md`).

Slice 1 binds config, `java.time.Clock`, the parser, and the in-memory store. Slice 2 adds the sync client and the data source.

```scala
Design.newDesign
  .bindInstance[ServerConfig](config)
  .bindInstance[java.time.Clock](clock)
  .bindInstance[javax.sql.DataSource](dataSource)          // slice 2
  .bindInstance[wvlet.uni.http.HttpSyncClient](syncClient) // slice 2
  .onShutdown(_.close())
  .bindImpl[ExpositionParser, PrometheusTextParser]
  .bindImpl[MetricsFetcher, HubMetricsScraper]             // slice 2
  .bindImpl[ReadingStore, TimescaleReadingStore]           // slice 2; in-memory until then
  .bindSingleton[PlatformServer]
  .onStart(_.start())
```

`bindInstance` is for a value the process already holds. `onShutdown(_.close())` closes the sync client. `PlatformServer` implements `AutoCloseable`. Session end calls `close`. `close` is idempotent.

Do not bind `ScrapeLoop`. `api.md` leaves a timer that calls `:scrape` outside v1. One scrape implementation serves `POST :scrape` only.

`PlatformServer.start` uses the functional handler, not the annotation router:

```scala
Http.server
  .withPort(config.listenPort)
  .withRxHandler { request =>
    Rx.single(route(request))
  }
  .start()
```

`withHost` stays unset. The documented default bind is `127.0.0.1` (`https://wvlet.org/uni/http/server.md`, builder list). Do not add a credential. Do not call `withDetailedErrors`. Do not throw `ServiceException`. That type sends the RPC error body, not `application/problem+json`.

Main calls `design.build[PlatformServer]` and keeps the process up with `Thread.currentThread().join()`, the join in the REST server's complete example. A JDK shutdown hook calls `PlatformServer.close`, which calls the server `stop()` documented on that page. Do not call `awaitTermination` unless the same page lists it on the returned server.

Request bodies larger than 4096 bytes are `413` with the problem document. `withMaxContentLength` defaults to 1 MiB on the built-in server and rejects a larger body before the handler, as a plain `413`. Leave that default. The handler returns the problem document for a body from 4097 bytes through the default cap. A body above the cap is the server's own `413`. That gap is accepted for v1.

## Commands

Run from `platform/`.

| Slice | Command | Done when |
| --- | --- | --- |
| 1. API module and parser | `./mill api.test` | Parser fixture tests and route tests pass. `web` is absent or unused. |
| 2. JDBC and scraper | `./mill api.test` | Slice 1 tests still pass. Fetch and SQL tests pass. Compose file exists. No database process was started. |
| 3. Scala.js client | `./mill web.fastLinkJS` then `./mill web.test` | `out/web/fastLinkJS.dest/main.js` exists. The decode test passes on Node. |

Slice 2's JDBC dependency is present before `./mill api.test` for that slice. Do not run `docker compose up`, `docker run`, or a Timescale container. The compose file is the only Docker artifact.

Other commands, not slice gates:

```sh
./mill resolve '__.compile'
./mill inspect api.compile
./mill --no-daemon api.test
```

## Slice 1. API module and parser

Deliver `platform/mill`, `platform/build.mill` without the JDBC dependency, the packages except `scrape` and the JDBC store, `PrometheusTextParser`, problem encoding, the route match, and an in-memory `ReadingStore` that already obeys pagination and the repeated-gauge rule.

Acceptance:

- `./mill api.test` passes.
- The living-room fixture and the silent-sensor case in Tests are green.
- `POST /v1/hubs/hall:scrape` and `POST /v1/hubs/hall%3Ascrape` reach the scrape handler.
- `GET /v1/gaugeSamples` and `GET /v1/scrapeResults` are `404` problem documents, not handlers.
- A last page omits `next_page_token`.
- `405` matches the body in Errors.

In-memory scrape does not open a socket. The scrape handler in this slice may record a `FAILED` scrape with `EXPOSITION_INVALID` when no fetcher is bound, or it may accept a test double. Slice 2 replaces that double with `HubMetricsScraper`. Do not persist a success without a parsed body.

## Slice 2. JDBC and scraper

Add the PostgreSQL driver, `platform/sql/schema.sql`, `platform/compose.yaml`, `TimescaleReadingStore`, and `HubMetricsScraper`. The process does not run DDL. Missing tables fail the call. They do not create themselves.

Acceptance:

- `./mill api.test` passes, including the fetch tests.
- A `302` from a local `Http.server` becomes `FAILED` / `UPSTREAM_STATUS`, not `SUCCEEDED`.
- A repeated equal gauge inserts a second row.
- Success leaves `error_detail` `NULL`.
- No test starts Timescale.

`compose.yaml` pins the image and does not start it:

```yaml
services:
  timescale:
    image: timescale/timescaledb-ha:pg18.7-ts2.32.2-oss@sha256:b9f4564beb6e231a8ba6cbf5e28c28cd97ccb6c8f38b18bc7467b961ace1261c
    environment:
      POSTGRES_PASSWORD: chillmate
      POSTGRES_USER: chillmate
      POSTGRES_DB: chillmate
    ports:
      - "127.0.0.1:5432:5432"
```

The password is a local placeholder. It is not an API credential. Do not add a `docker compose up` target.

Data source class is `org.postgresql.ds.PGSimpleDataSource` (`https://jdbc.postgresql.org/documentation/datasource/`). Set server, port, database, user, and password with the setters on that page. No second pool. Each call takes one connection. `setAutoCommit(false)`, then insert, then `commit`. On failure, `rollback` and rethrow. Close the connection in `finally` (`https://docs.oracle.com/en/java/javase/25/docs/api/java.sql/java/sql/Connection.html`). Placeholders are `?` (`https://docs.oracle.com/en/java/javase/25/docs/api/java.sql/java/sql/PreparedStatement.html`). Do not concatenate values into SQL.

## Slice 3. Scala.js client

The page in `platform/docs/design/frontend.md`, bound to the paths in Routes. No writes. No scrape of device port 80. No JDBC. No `java.net.ServerSocket`. No chart, no scalatags, no `RxElement`.

Browser calls use one `Http.client.newAsyncClient` for the page. Do not call `close()` on it. The documented `close()` example is the sync client. `newSyncClient` throws `NotImplementedError` in the browser.

```scala
import wvlet.uni.http.{Http, Request}

val client = Http.client.newAsyncClient

client.send(Request.get(url).withAccept("application/json"))
```

`send` returns only 2xx, as `Rx`. Any other status throws `HttpException`, or `HttpMaxRetryException` after retries. Both can carry the response. `contentAsString` is `Option[String]`. An empty option is the error state. Do not pass `"{}"` to `Weaver.fromJson`. Decode only when the body is present. A decode failure is the same error state as a failed status.

Reads, and no others:

| Region | Request |
| --- | --- |
| Hubs | `GET /v1/hubs` |
| Sensors | `GET /v1/hubs/{hub}/sensors` |
| Now | `GET /v1/hubs/{hub}/sensors/{sensor}` |
| Samples | `GET /v1/hubs/{hub}/sensors/{sensor}/samples` |

`{hub}` and `{sensor}` are the last segments of the resource `name`. There is no `parent` query. First-page calls omit `page_size`. The Next button is shown only when `next_page_token` is present. Send that token back unchanged. Do not parse it. Do not put it in the fragment or in a log.

Samples add `metric`, `interval_start`, and `interval_end`. Window `1h` is now minus one hour. `24h` is now minus 24 hours. `7d` is now minus 7 days. `interval_end` is now. Both are UTC with `Z`. Missing or unknown window is `24h`. Default metric is `mijia_temperature_celsius` when Now includes it, otherwise the first gauge Now shows.

Hub button title is the resource `name`. The API defines no other hub title. Sensor button title is `display_name`. Now reads `latest_samples` in payload order, except `mijia_temperature_celsius` is the large figure and is not repeated. Units and the rest of the layout stay in `frontend.md`. They are not response fields.

`main.js` imports `./style.css`, then the linked entry `../out/web/fastLinkJS.dest/main.js` when Vite is run from `platform/web`. Do not import `target/scala-3.x/app-fastopt/main.js`. `vite.config.js` is only `base: "./"`. Dev dependency is Vite. No `marked`. No chart package. The book pins no npm version. Do not invent one.

Ship Atkinson Hyperlegible regular and bold under `platform/web/fonts/` with the license file from `https://www.brailleinstitute.org/freefont/`. Do not load Google Fonts.

Acceptance:

- `./mill web.fastLinkJS` writes `main.js`.
- `./mill web.test` decodes the list-hubs JSON from `api.md` and fails if `name` is dropped.
- The test does not open a browser and does not use jsdom.

## Routes

Match `request.path` after this rewrite: if the path contains the characters `%3A` or `%3a`, replace that sequence with `:`. Do not decode any other escape. `URLDecoder` is the wrong tool. It turns `+` into a space.

A method this contract does not list, on a path it does list, is `405` with `Allow`. Any other path is `404`.

| Method | Path | `operationId` | `Allow` on 405 |
| --- | --- | --- | --- |
| `GET` | `/v1/hubs` | `listHubs` | `GET, POST` |
| `POST` | `/v1/hubs` | `createHub` | `GET, POST` |
| `GET` | `/v1/hubs/{hub}` | `getHub` | `GET, PATCH, DELETE` |
| `PATCH` | `/v1/hubs/{hub}` | `updateHub` | `GET, PATCH, DELETE` |
| `DELETE` | `/v1/hubs/{hub}` | `deleteHub` | `GET, PATCH, DELETE` |
| `POST` | `/v1/hubs/{hub}:scrape` | `scrapeHub` | `POST` |
| `GET` | `/v1/hubs/{hub}/sensors` | `listSensors` | `GET` |
| `GET` | `/v1/hubs/{hub}/sensors/{sensor}` | `getSensor` | `GET` |
| `GET` | `/v1/hubs/{hub}/sensors/{sensor}/samples` | `listSamples` | `GET` |
| `GET` | `/v1/hubs/{hub}/sensors/{sensor}/samples/{sample}` | `getSample` | `GET` |
| `GET` | `/v1/hubs/{hub}/scrapes` | `listScrapes` | `GET` |
| `GET` | `/v1/hubs/{hub}/scrapes/{scrape}` | `getScrape` | `GET` |

`{hub}`, `{sensor}`, `{sample}`, and `{scrape}` are id segments, not the resource `name`. An id that fails its pattern is `400`. A well-formed id that is absent is `404`.

Success `Content-Type` is `application/json`. Error `Content-Type` is `application/problem+json`. `Accept` is ignored. Every response includes `X-Request-Id`. Echo a request header that matches `^[A-Za-z0-9._-]{1,128}$`. Otherwise generate one. An invalid incoming value is ignored, not rejected.

`Cache-Control` on success: lists, hubs, sensors, and scrapes send `no-store`. `getSample` sends `private, max-age=31536000, immutable`. Every problem response sends `no-store`.

Documented response factories (`https://wvlet.org/uni/http/server.md`, Response Factory Methods): `Response.ok`, `Response.created`, `Response.noContent`, `Response.badRequest`, `Response.notFound`, `Response.internalServerError`. `withJsonContent` sets `application/json`. `addHeader` sets `Location`, `Allow`, `Cache-Control`, `X-Request-Id`, and `Content-Type`. For `405`, `409`, `413`, `415`, and `422`, use a status member that the same `Response` section or the `HttpStatus` module reference already names. Do not invent a status identifier. The numeric status in the tests is the contract.

Create `201` sets `Location` to the HTTP path (`/v1/hubs/hall`), not the relative name. Scrape `201` sets `Location` to `/v1/hubs/{hub}/scrapes/{scrape}`. Delete `204` has an empty body. Scrape `201` means the scrape row was stored, including `FAILED`. It does not mean gauges changed.

Unknown query keys are `400`. Read the query from `request.uri` (`request.getQueryParam` is documented for one key). Do not let an annotation binder ignore extra keys. Unknown JSON keys on a request object are `400`. Uni's body binder ignores unknown fields. Do not use it for this API. Parse with `JSON.parse` (`import wvlet.uni.json.*`) and reject a key outside the allow-list. Bad text throws `JSONParseException`, which is `400`.

Request body cap for hub writes and `:scrape` is 4096 bytes. Larger is `413`. A body requires `Content-Type: application/json` or `application/json; charset=utf-8`. Anything else is `415`. JSON is UTF-8. Invalid UTF-8 is `400`. `:scrape` body is omitted or `{}`. Any field is `400`.

Hub id pattern: `^[a-z][a-z0-9-]{2,61}[a-z0-9]$`, length 4 to 63. Create takes `hub_id` as a query parameter and a body whose only field is `metrics_url`. `name` in the body is `400`. Duplicate `hub_id` is `409` `ALREADY_EXISTS`.

Patch allows `metrics_url` only. `update_mask` omitted means every populated writable field. Empty mask, or an omitted mask with `{}`, returns the hub unchanged. `*` replaces mutable fields and does not clear `name`, `create_time`, or `update_time`. Any other mask is `400`. No create-on-update. Success is `200` and the full hub.

Delete of a missing hub is `404`. A second delete is `404`. If any sensor, sample, or scrape exists and `force` is omitted or `false`, return `400` `FAILED_PRECONDITION`. `force=true` deletes the hub and those children in one commit. `force` accepts only `true` and `false`.

`metrics_url` rules, all of them: absolute `http` URL, parsed path exactly `/metrics`, no userinfo, no query, no fragment, scheme lowercase, host is a name or an IPv4 address or a bracketed IPv6 literal, port if present is 1 through 65535. The pattern `^http://[^/?#@\s]+/metrics$` is a fast reject. The parsed-URI rules are also normative (`https://www.rfc-editor.org/rfc/rfc3986`). No host allow-list.

List order:

| List | Order |
| --- | --- |
| Hubs | Hub id ascending |
| Sensors | Sensor id ascending |
| Samples | `observed_at`, metric, sample id, all ascending |
| Scrapes | `started_at` descending, then scrape id descending |

Sample filters: `metric`, `interval_start` inclusive, `interval_end` exclusive, compared on `observed_at`. End earlier than start is `400`. Equal bounds are an empty page. A missing hub or sensor is `404`, not an empty page.

`latest_samples` is the newest stored sample per metric. A tie uses the greater sample id. Order in the array is firmware family order: temperature, humidity, battery, weight, RSSI, reading age. A metric never stored is absent. The array is never empty, because a sensor is created only when a sample is stored. A missing value is not `0` and not `null`. `mijia_reading_age_seconds` is the number stored at scrape time. It does not tick on Get.

Timestamps are RFC 3339 with an offset (`https://www.rfc-editor.org/rfc/rfc3339#section-5.6`). The service writes UTC and `Z`. A seconds field of `60` is rejected. Fractional seconds are allowed on input. Compare by instant.

While editing routes, update `openapi.yaml` so it matches this plan: add the `405` response, add `method-not-allowed` to `Problem.type` and `METHOD_NOT_ALLOWED` to `Problem.code`, add `Cache-Control: no-store` on every problem response including the inline `409` and delete `400`, and replace the failed-scrape `error_detail` example with the fixed sentence. Do not add `GET /v1/gaugeSamples` or `GET /v1/scrapeResults`.

## Errors

`application/problem+json` (`https://www.rfc-editor.org/rfc/rfc9457`). `status` matches the HTTP status. Do not parse `detail`. `type` is a tag (`https://www.rfc-editor.org/rfc/rfc4151`). Do not fetch it. `instance` is `urn:chillmate:request:{request_id}`. No problem body contains a stack, SQL, an exception class, an upstream body, an idempotency key, or `metrics_url`.

`errors[]` uses `pointer` (RFC 6901) for a JSON field, or `parameter` for a query, path, or header.

| HTTP | `code` | `type` | When |
| --- | --- | --- | --- |
| 400 | `INVALID_ARGUMENT` | `tag:chillmate,2026-12-02:invalid-argument` | Bad id, bad JSON, bad timestamp, bad page, inverted interval, bad mask, unknown field, unknown query |
| 400 | `FAILED_PRECONDITION` | `tag:chillmate,2026-12-02:failed-precondition` | Delete while children exist and `force` is not true |
| 404 | `NOT_FOUND` | `tag:chillmate,2026-12-02:not-found` | Missing resource or missing parent |
| 405 | `METHOD_NOT_ALLOWED` | `tag:chillmate,2026-12-02:method-not-allowed` | Method not listed for a known path. `Allow` is required (`https://www.rfc-editor.org/rfc/rfc9110#section-10.2.1`, section 15.5.6). |
| 409 | `ALREADY_EXISTS` | `tag:chillmate,2026-12-02:already-exists` | `hub_id` already used |
| 409 | `ABORTED` | `tag:chillmate,2026-12-02:aborted` | Same idempotency key still running |
| 413 | `PAYLOAD_TOO_LARGE` | `tag:chillmate,2026-12-02:payload-too-large` | Body over 4096 bytes |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | `tag:chillmate,2026-12-02:unsupported-media-type` | Body without the JSON content type |
| 422 | `IDEMPOTENCY_KEY_REUSED` | `tag:chillmate,2026-12-02:idempotency-key-reused` | Same key, different request bytes |
| 500 | `INTERNAL` | `tag:chillmate,2026-12-02:internal` | Service failure. No scrape row and no hub write committed. |

`500` `detail` is fixed: `The service failed. Retry if the method is safe to retry.`

Bodies. `instance` in tests may be any URN of that shape. `title` is stable per type.

Negative `page_size`:

```json
{
  "type": "tag:chillmate,2026-12-02:invalid-argument",
  "title": "Invalid argument",
  "status": 400,
  "detail": "page_size must be an integer greater than or equal to 0.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "INVALID_ARGUMENT",
  "errors": [
    {
      "detail": "page_size must be an integer greater than or equal to 0.",
      "parameter": "page_size",
      "code": "INVALID_ARGUMENT"
    }
  ]
}
```

Rejected `metrics_url`. The body does not echo the URL:

```json
{
  "type": "tag:chillmate,2026-12-02:invalid-argument",
  "title": "Invalid argument",
  "status": 400,
  "detail": "metrics_url must be an http URL with path /metrics and no userinfo.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "INVALID_ARGUMENT",
  "errors": [
    {
      "detail": "metrics_url must be an http URL with path /metrics and no userinfo.",
      "pointer": "#/metrics_url",
      "code": "INVALID_ARGUMENT"
    }
  ]
}
```

Missing resource:

```json
{
  "type": "tag:chillmate,2026-12-02:not-found",
  "title": "Not found",
  "status": 404,
  "detail": "The resource does not exist.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "NOT_FOUND"
}
```

Method not allowed. Header `Allow` is the path's list. Header `Cache-Control` is `no-store`.

```json
{
  "type": "tag:chillmate,2026-12-02:method-not-allowed",
  "title": "Method not allowed",
  "status": 405,
  "detail": "This method is not allowed on this path.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "METHOD_NOT_ALLOWED"
}
```

Delete blocked by children:

```json
{
  "type": "tag:chillmate,2026-12-02:failed-precondition",
  "title": "Failed precondition",
  "status": 400,
  "detail": "The hub still has sensors, samples, or scrapes. Retry with force=true to delete them, or leave the hub.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "FAILED_PRECONDITION"
}
```

Duplicate hub:

```json
{
  "type": "tag:chillmate,2026-12-02:already-exists",
  "title": "Already exists",
  "status": 409,
  "detail": "A hub with that hub_id already exists.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "ALREADY_EXISTS",
  "errors": [
    {
      "detail": "A hub with that hub_id already exists.",
      "parameter": "hub_id",
      "code": "ALREADY_EXISTS"
    }
  ]
}
```

Key still running:

```json
{
  "type": "tag:chillmate,2026-12-02:aborted",
  "title": "Request aborted",
  "status": 409,
  "detail": "A request with this Idempotency-Key is still running.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "ABORTED"
}
```

Key reused:

```json
{
  "type": "tag:chillmate,2026-12-02:idempotency-key-reused",
  "title": "Idempotency key reused",
  "status": 422,
  "detail": "Idempotency-Key was reused with a different request.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "IDEMPOTENCY_KEY_REUSED",
  "errors": [
    {
      "detail": "Idempotency-Key was reused with a different request.",
      "parameter": "Idempotency-Key",
      "code": "IDEMPOTENCY_KEY_REUSED"
    }
  ]
}
```

Body too large:

```json
{
  "type": "tag:chillmate,2026-12-02:payload-too-large",
  "title": "Payload too large",
  "status": 413,
  "detail": "The request body must be at most 4096 bytes.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "PAYLOAD_TOO_LARGE"
}
```

Wrong media type:

```json
{
  "type": "tag:chillmate,2026-12-02:unsupported-media-type",
  "title": "Unsupported media type",
  "status": 415,
  "detail": "Content-Type must be application/json.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "UNSUPPORTED_MEDIA_TYPE"
}
```

Internal:

```json
{
  "type": "tag:chillmate,2026-12-02:internal",
  "title": "Internal error",
  "status": 500,
  "detail": "The service failed. Retry if the method is safe to retry.",
  "instance": "urn:chillmate:request:6f1c2a8e4b1d4a43",
  "code": "INTERNAL"
}
```

`404` and `405` are heuristically cacheable (`https://www.rfc-editor.org/rfc/rfc9110#section-15.1` and section 15.5.5). `no-store` is what stops a cached `404` from hiding a hub created later.

## Idempotency

Optional `Idempotency-Key` on `POST /v1/hubs` and `POST /v1/hubs/{hub}:scrape`. Lowercase UUID. Not required. The server stores the key with the method, path, raw query, and raw body. It does not canonicalize the query. The store write and the side effect commit together. TTL is 24 hours from receipt.

| Situation | Result |
| --- | --- |
| First time | Run the call. Store status, `Content-Type`, and body bytes. |
| Retry, same bytes, finished | Replay that status, `Content-Type`, and body. No second side effect. |
| Retry while the first is running | `409` `ABORTED` |
| Same key, different bytes | `422` |

Replay of a problem keeps `application/problem+json`. A replay sent as `application/json` fails the test. The key is process-wide. v1 has no caller identity.

## Pagination

`page_size` and `page_token` are optional. Omitted or `0` means 50. Above 1000 becomes 1000. Negative, fractional, or non-integer is `400`. A new `page_size` on a later page is honored. Any other list argument that differs from the call that issued the token is `400`.

The token is not a timestamp, not a credential, and not base64 of a readable cursor. Base64 of a transparent cursor is not enough (`https://google.aip.dev/158`). Store the cursor in `page_cursor`. The token is 32 random bytes, base64url, matching `^[A-Za-z0-9_-]+$`. The client never sees the sort key.

`fingerprint` is the canonical list name, parent, and filters, excluding `page_size`. `sort_key` is the full key of the last returned row:

| List | Stored key |
| --- | --- |
| Hubs | hub id |
| Sensors | hub id and sensor id |
| Samples | `observed_at`, metric, sample id |
| Scrapes | `started_at`, scrape id |

Read `page_size + 1` rows. If the extra row exists, store a cursor and return `next_page_token`. If it does not, omit the field. Never return `""` and never return `null`.

Keyset predicates so two rows with one equal leading column are both returned:

```sql
-- samples, ascending
AND (observed_at, metric, sample_id) > (?, ?, ?)
ORDER BY observed_at, metric, sample_id

-- scrapes, descending
AND (started_at, scrape_id) < (?, ?)
ORDER BY started_at DESC, scrape_id DESC
```

Row comparison is PostgreSQL's (`https://www.postgresql.org/docs/18/functions-comparisons.html#ROW-WISE-COMPARISON`). Do not continue with `time > ?` alone.

## SQL

Apply `platform/sql/schema.sql` out of band. The image already creates the `timescaledb` extension in new databases (`platform/docs/research/timescale.md`). Still include:

```sql
CREATE EXTENSION IF NOT EXISTS timescaledb;
```

Hypertables use `CREATE TABLE ... WITH (tsdb.hypertable, ...)`. The first `timestamptz` column is the partition column. It is `NOT NULL`. Default chunk interval stays 7 days. A unique index or primary key on a hypertable must include that column (`https://www.tigerdata.com/docs/learn/data-model/primary-keys-time-and-uniqueness`). A hypertable may reference a normal table. A hypertable may not reference a hypertable (`https://www.tigerdata.com/docs/deploy/limitations`). `sample` does not reference `scrape`.

`hub` and `sensor` are normal tables. `scrape` and `sample` are hypertables. Identity of a scrape or sample inside one chunk is `(hub, id, time)`. The application generates a 20-character `[a-z0-9]{20}` id. The database cannot enforce that id alone, because the unique key must include time.

```sql
CREATE EXTENSION IF NOT EXISTS timescaledb;

CREATE TABLE hub (
  hub_id      TEXT        PRIMARY KEY,
  metrics_url TEXT        NOT NULL,
  create_time TIMESTAMPTZ NOT NULL,
  update_time TIMESTAMPTZ NOT NULL
);

CREATE TABLE sensor (
  hub_id       TEXT NOT NULL REFERENCES hub (hub_id) ON DELETE CASCADE,
  sensor_id    TEXT NOT NULL,
  display_name TEXT NOT NULL,
  mac          TEXT NOT NULL,
  PRIMARY KEY (hub_id, sensor_id)
);

CREATE TABLE scrape (
  started_at   TIMESTAMPTZ NOT NULL,
  hub_id       TEXT        NOT NULL REFERENCES hub (hub_id) ON DELETE CASCADE,
  scrape_id    TEXT        NOT NULL,
  state        TEXT        NOT NULL,
  finished_at  TIMESTAMPTZ NOT NULL,
  metrics_url  TEXT        NOT NULL,
  http_status  INTEGER     NULL,
  sensor_count INTEGER     NOT NULL,
  sample_count INTEGER     NOT NULL,
  error_code   TEXT        NULL,
  error_detail TEXT        NULL,
  PRIMARY KEY (hub_id, scrape_id, started_at),
  CONSTRAINT scrape_error_detail_absent_on_success
    CHECK (state <> 'SUCCEEDED' OR error_detail IS NULL)
) WITH (
  tsdb.hypertable,
  tsdb.segmentby = 'hub_id',
  tsdb.orderby = 'started_at DESC'
);

CREATE INDEX ON scrape (hub_id, started_at DESC, scrape_id);

CREATE TABLE sample (
  observed_at TIMESTAMPTZ      NOT NULL,
  hub_id      TEXT             NOT NULL,
  sensor_id   TEXT             NOT NULL,
  sample_id   TEXT             NOT NULL,
  metric      TEXT             NOT NULL,
  value       DOUBLE PRECISION NOT NULL,
  scrape_id   TEXT             NOT NULL,
  PRIMARY KEY (hub_id, sensor_id, sample_id, observed_at),
  FOREIGN KEY (hub_id, sensor_id) REFERENCES sensor (hub_id, sensor_id) ON DELETE CASCADE
) WITH (
  tsdb.hypertable,
  tsdb.segmentby = 'hub_id',
  tsdb.orderby = 'observed_at DESC'
);

CREATE INDEX ON sample (hub_id, sensor_id, observed_at, metric, sample_id);

CREATE TABLE idempotency_key (
  key_value     TEXT        PRIMARY KEY,
  method        TEXT        NOT NULL,
  path          TEXT        NOT NULL,
  raw_query     TEXT        NOT NULL,
  body_sha256   BYTEA       NOT NULL,
  http_status   INTEGER     NULL,
  content_type  TEXT        NULL,
  response_body BYTEA       NULL,
  received_at   TIMESTAMPTZ NOT NULL
);

CREATE TABLE page_cursor (
  token       TEXT        PRIMARY KEY,
  list_name   TEXT        NOT NULL,
  fingerprint TEXT        NOT NULL,
  sort_key    TEXT        NOT NULL,
  created_at  TIMESTAMPTZ NOT NULL
);
```

`http_status` is `NULL` when no status was received. Do not store `0`. `error_detail` is `NULL` on success. `state` is `SUCCEEDED` or `FAILED`. A `FAILED` scrape inserts the scrape row and no sample rows, in that same transaction. `SUCCEEDED` may insert zero samples. `error_code` is `NULL` only when `state` is `SUCCEEDED`.

Latest sample per metric. `DISTINCT ON` is PostgreSQL (`https://www.postgresql.org/docs/18/sql-select.html#SQL-DISTINCT`):

```sql
SELECT DISTINCT ON (metric)
       observed_at, sample_id, metric, value, scrape_id
FROM sample
WHERE hub_id = ? AND sensor_id = ?
ORDER BY metric, observed_at DESC, sample_id DESC
```

The handler then orders those rows in firmware family order.

JDBC text the store must use. Names can match these strings so `SqlTextTest` can see them.

```sql
INSERT INTO hub (hub_id, metrics_url, create_time, update_time)
VALUES (?, ?, ?, ?)

INSERT INTO scrape (
  started_at, hub_id, scrape_id, state, finished_at, metrics_url,
  http_status, sensor_count, sample_count, error_code, error_detail
) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)

INSERT INTO sensor (hub_id, sensor_id, display_name, mac)
VALUES (?, ?, ?, ?)

INSERT INTO sample (observed_at, hub_id, sensor_id, sample_id, metric, value, scrape_id)
VALUES (?, ?, ?, ?, ?, ?, ?)

SELECT observed_at, sample_id, metric, value, scrape_id
FROM sample
WHERE hub_id = ?
  AND sensor_id = ?
  AND (? IS NULL OR metric = ?)
  AND (? IS NULL OR observed_at >= ?)
  AND (? IS NULL OR observed_at < ?)
  AND (? IS NULL OR (observed_at, metric, sample_id) > (?, ?, ?))
ORDER BY observed_at, metric, sample_id
LIMIT ?
```

`LIMIT ?` is a parameter. There is no `time > ?` page predicate.

## Scraper rules

`HubMetricsScraper.fetch` uses one sync client for the process:

```scala
Http.client
  .withConnectTimeoutMillis(5000)
  .withReadTimeoutMillis(10000)
  .noRetry
  .newSyncClient
```

`withReadTimeoutMillis(5000)` is the backend note. Do not use it. Five seconds is the connect budget only.

`send` returns only 2xx. Other statuses throw `HttpException`, or `HttpMaxRetryException` even when `noRetry` is set. Catch those two and `java.io.IOException`. Anything else propagates and is `500`. It is not a stored success. Do not read `getMessage`, `getClass`, or the response body into `error_detail` or a problem document. `HttpException` carries the upstream body (`https://wvlet.org/uni/http/client.md`, Error Handling). Drop it.

Read the body with `sendStreaming`. Both client types share that method on the client page. Stop at 1048576 bytes. Do not decode bytes past the cap. Do not use `contentAsBytes` as the cap. The client page shows no max-length setting. A body over the cap is `EXPOSITION_INVALID` and stores no samples.

Do not call a redirect setting. The client page has none. Do not send a second request on a 3xx. Before this slice is done, read `JavaHttpChannel` for Uni `2026.4.3`. If it follows redirects, stop. The redirect test is the gate.

`response.header("Content-Type")` must start with `text/plain`. `text/plain; version=0.0.4` is valid. `text/plain` with no parameter is valid. OpenMetrics and protobuf are `EXPOSITION_INVALID`. Decode the accepted body as UTF-8. Invalid UTF-8 is `EXPOSITION_INVALID`. The body is not stored and not logged.

One `Clock.instant` is `observed_at` for every sample in that scrape. The exposition has no timestamp. `started_at` is the instant the fetch starts. `finished_at` is the instant the row is ready. `metrics_url` on the scrape is the URL fetched. A later hub update does not rewrite it.

`error_detail` sentences, exact, one per code:

| `error_code` | `error_detail` |
| --- | --- |
| `UPSTREAM_UNAVAILABLE` | `The hub could not be reached.` |
| `UPSTREAM_STATUS` | `The hub returned an HTTP status other than 200.` |
| `EXPOSITION_INVALID` | `The metrics exposition was rejected.` |
| `SENSOR_CONFLICT` | `A sensor id on this hub is already stored with a different MAC.` |

`UPSTREAM_UNAVAILABLE`: no HTTP status. Timeout, DNS, or connection failure. `http_status` stays `NULL`. `UPSTREAM_STATUS`: any status other than 200, including a redirect. Store that status. Counts are 0. `FAILED` commits no samples and no new sensors.

### Parser

`PrometheusTextParser` accepts the text the firmware test expects. `# HELP` and `# TYPE` are not samples. A metric name outside the six families is skipped, not a failure. A sample line of one of the six families is stored even when that family's `# TYPE` line is missing. Do not drop it as `untyped`.

These fail the whole body, with no partial sample list: a sample missing `name` or `mac`, a label value containing a quote, a backslash, or a newline, a display name over 128 characters, a MAC over 64 characters, or any other parse failure. The firmware formatter does not escape quotes. This API rejects a label that contains one.

Label text is copied as reported. The id does not reorder labels. Sensor id: if the `name` label matches the hub id pattern, that label is the id (`living-room`). Otherwise the server assigns `s` plus 20 lowercase hex digits and reuses it for the same hub, display name, and MAC. The same sensor id already stored with a different MAC is `SENSOR_CONFLICT`. No samples from that scrape are stored.

A sensor with no known quantities, no RSSI, and no age contributes no sample lines and is not created. Its name does not appear. A later scrape that omits a metric does not delete the old sample. A sensor that drops out of one exposition is not deleted.

Floats in the exposition may be negative (`-10.0`). Integers have no decimal point (`87`, `-70`, `12`). Stored `value` is a double. JSON may later render a whole number as `87` or `87.0`. Clients must accept both. Do not clamp to a physical range.

Gauges repeat the last value on the device. This API still inserts a new sample. Do not compare with `lastReading`. Do not special-case `mijia_reading_age_seconds`. The research `gauge_sample (time, gauge_id, value)` table is not this schema. A value-only row cannot keep the sample id the page token needs.

## Tests

JVM tests extend `wvlet.uni.test.UniTest`. Substitute a port with `bindInstance` on a stacked `Design`. The web test is uTest on Node.

Parser fixture. Copy this body from `firmware/test/test_native/test_report.cpp`, function `test_prometheus_lists_one_sample_per_known_quantity`. It is one sensor, `living-room`, MAC `A4:C1:38:02:83:F4`. The body ends with a newline.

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

`test_prometheus_gives_a_silent_sensor_no_samples` calls `toPrometheus` with that sensor plus `kSilentSensor` (`attic`, MAC `A4:C1:38:00:00:01`, no quantities, no RSSI, no age). A silent sensor adds no sample lines, so those bytes are the fixture above. The string does not contain `attic`.

| Test | Assert |
| --- | --- |
| `PrometheusTextParserTest.parsesLivingRoomFixture` | Six samples. Values `23.4`, `46.7`, `87`, `71.5`, `-70`, `12`. Labels `living-room` and `A4:C1:38:02:83:F4`. Metric order is the fixture order. |
| `PrometheusTextParserTest.silentSensorAddsNoSamples` | The same fixture yields no sample whose `name` label is `attic` or whose MAC is `A4:C1:38:00:00:01`. A second body that is only the six `# HELP` / `# TYPE` pairs and no sample lines yields an empty success. |
| `PrometheusTextParserTest.knownFamilyWithoutTypeIsStored` | A `mijia_temperature_celsius` sample line with no `# TYPE` line is one sample, not a failure and not an empty success. |
| `PrometheusTextParserTest.unknownMetricIsSkipped` | A sample line whose name is not one of the six families is dropped. The living-room samples remain. |
| `PrometheusTextParserTest.badLabelFailsTheBody` | A label value that contains a quote fails the body. The result has no samples. |
| `ProblemBodyTest` | Each body in Errors, including `405` and the fixed `500` detail. `Content-Type` is `application/problem+json`. `Cache-Control` is `no-store`. |
| `RouteTest.methodNotAllowed` | `POST /v1/hubs/hall` is `405`. `Allow` is `GET, PATCH, DELETE`. |
| `RouteTest.scrapeColon` | `POST /v1/hubs/hall:scrape` and `POST /v1/hubs/hall%3Ascrape` hit scrape. `GET /v1/gaugeSamples` is `404`. |
| `PageTokenTest.sameTimestampIsNotSkipped` | Two samples with one `observed_at` and `page_size=1` both appear across two pages. The last page has no `next_page_token` key. |
| `PageTokenTest.defaultPageSize` | Omitted `page_size` and `page_size=0` mean 50. `page_size=-1` is the negative-page problem body. |
| `FetchPolicyTest.timeouts` | The client is built with connect `5000`, read `10000`, and `noRetry`. |
| `FetchPolicyTest.redirectIsUpstreamStatus` | A local server returns `302`. The stored scrape is `FAILED`, `UPSTREAM_STATUS`, and not `SUCCEEDED`. If this fails because the channel followed the redirect, stop the slice. |
| `FetchPolicyTest.stopsAtBodyCap` | More than 1048576 bytes is `EXPOSITION_INVALID`. No samples stored. |
| `FetchPolicyTest.textPlainPrefix` | `text/plain` without `version=0.0.4` is accepted. `application/octet-stream` is `EXPOSITION_INVALID`. |
| `StoreTest.repeatedGaugeInsertsAnotherRow` | Two scrapes of the same fixture insert 12 samples, not 6. |
| `StoreTest.successLeavesErrorDetailNull` | `SUCCEEDED` has `error_detail` `NULL` and no `error_code`. |
| `StoreTest.errorDetailIsTheFixedSentence` | Each failure code stores its sentence from the table and nothing else. |
| `SqlTextTest` | Sample list SQL uses `(observed_at, metric, sample_id) > (?, ?, ?)`. It does not use `time > ?`. Inserts use `?`. |
| `ListHubsDecodeTest` | Scala.js. The list-hubs JSON from `api.md`. `name` is `hubs/hall`. |

Route tests may bind `Http.server.withPort(0)` on loopback and call it with the sync client. That is not Timescale. Do not point a test at a real hub.

## Boundaries

Always:

- Run the slice command before calling the slice done.
- Keep `openapi.yaml` aligned with the amendments in this plan.
- Reject unknown request fields and unknown query parameters.
- Bind the server to loopback.

Never:

- Edit `firmware/` or `cad/`.
- Start Timescale, including `docker compose up` and Testcontainers.
- Add `uni-netty`, ZIO, Cats, CORS, OAuth, an API key, or a host allow-list.
- Register the scrape path as a Uni `:param` template.
- Skip equal gauge values.
- Copy an exception class, exception message, stack, SQL, or upstream body into `error_detail` or a problem.
- Put a `parent` query on the panel.
- Call `newSyncClient` from browser code.

Ask before:

- Changing a pin in Versions.
- Adding a dependency that this plan does not name.
- Shipping `:scrape` if `JavaHttpChannel` follows redirects.

## Not in these slices

No repeating scrape loop. No liveness path. No rate limit. No ETag. No `order_by`. No schedule resource. No shared JVM/JS module. No migration library. No chart. No login screen. `Deprecation` and `Sunset` are not sent.

## Sources

| Claim | Path or URL |
| --- | --- |
| Wire contract | `platform/docs/design/openapi.yaml`, `platform/docs/design/api.md` |
| Fixes | `platform/docs/design/api-review.md` |
| Uni versions, Design, HTTP, UniTest, Rx | `platform/docs/research/uni-http.md` |
| Scala.js limits and Vite | `platform/docs/research/uni-frontend.md` |
| Exposition | `platform/docs/research/firmware-metrics.md`, `firmware/test/test_native/test_report.cpp` |
| Hypertable and image pin | `platform/docs/research/timescale.md` |
| AIP quotes | `platform/docs/research/aip-136.md` |
| Page behavior | `platform/docs/design/frontend.md` |
| REST server, `request.path`, response factories | `https://wvlet.org/uni/http/server.md` |
| HTTP client, `sendStreaming`, timeouts, `noRetry` | `https://wvlet.org/uni/http/client.md` |
| Mill launcher and header | `https://mill-build.org/mill/cli/installation-ide.html` |
| Mill Scala.js module | `https://mill-build.org/mill/scalalib/web-examples.html` |
| Mill tests | `https://mill-build.org/mill/scalalib/testing.html` |
| pgJDBC pin | `https://jdbc.postgresql.org/download/` |
| Unique key includes partition column | `https://www.tigerdata.com/docs/learn/data-model/primary-keys-time-and-uniqueness` |

`JavaHttpChannel` was not read while writing this plan. The redirect test is still required. SQL in this file was not executed. Mill `1.4.1` was not run.
