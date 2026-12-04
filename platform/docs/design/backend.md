# Backend

One Mill JVM module scrapes configured hub `GET /metrics` URLs, writes TimescaleDB, and serves a loopback JSON read API. Wiring is wvlet Design constructor injection. This note names the module, the types, and the bindings. It is not the program.

Checked against the research notes and the linked docs on 2026-12-02. Nothing here was compiled, and no SQL was executed.

## Module

New code stays under `platform/`. One production module, `api`, in `platform/build.mill`. Mill maps `object api extends ScalaModule` to `platform/api/src` and a nested `test` to `platform/api/test/src` ([Scala module configuration](https://mill-build.org/mill/scalalib/module-config.html), [mill-jvm-modules source layout](file:///home/worxbend/.agents/skills/mill-jvm-modules/references/configuration.md)).

| Piece | Choice | Source |
| --- | --- | --- |
| Scala | `3.9.0` | [Uni installation](https://wvlet.org/uni/guide/installation.md): Scala 3.9 or newer. The book example is `scalaVersion := "3.9.0"`. |
| JDK | 25, for the build and the running process | [Uni installation](https://wvlet.org/uni/guide/installation.md): JDK 25. The built-in `Http.server` needs JDK 24+ ([REST server](https://wvlet.org/uni/http/server.md)). |
| Uni | `org.wvlet.uni::uni:2026.4.3` | Same installation page and the REST server quick start. `2026.4.3` is on `https://repo.wvlet.org/maven2`, not the newest Maven Central copy named there (`2026.1.41`). |
| Tests | `org.wvlet.uni::uni-test:2026.4.3` on the test module only | [UniTest quick start](https://wvlet.org/uni/unitest/index.md). Framework class `wvlet.uni.test.Framework`. |
| JDBC | `org.postgresql:postgresql` | [pgJDBC data sources](https://jdbc.postgresql.org/documentation/datasource/). Pin one release in `mvnDeps`. No floating tag. |
| Not on the classpath | `uni-netty`, ZIO, Cats | The built-in server is the `uni` module. This is an application, not a Cats or ZIO program. |

`def repositories` appends `https://repo.wvlet.org/maven2`, the Mill line on the [installation page](https://wvlet.org/uni/guide/installation.md). `def mvnDeps` uses Mill's `mvn"..."` form ([module configuration](https://mill-build.org/mill/scalalib/module-config.html)). The test module sets `testFramework` to `wvlet.uni.test.Framework`. Mill documents that task for a framework without a `TestModule.*` alias ([testing Scala](https://mill-build.org/mill/scalalib/testing.html)). There is no `TestModule.UniTest` on that page.

Package root is `com.worxbend.chillmate.platform`, not `com.worxbend.chillmate.platform.api`. The Mill module name and the package root are different.

## Layers

Dependencies point inward. Domain has no I/O. Application owns the use case and the ports. Adapters implement the ports. Design is the only place that names an adapter class.

### Domain

| Type | Role |
| --- | --- |
| `HubUrl` | A hub URL that already passed the rules below. The scraper accepts this type and does not re-parse a raw string. |
| `GaugeId` | Identity of one gauge series. `text` is the exposition sample line with the value removed, labels in the order the body printed them. |
| `ParsedGauge` | `GaugeId` plus the parsed reading. No timestamp. The exposition has none ([firmware metrics](../research/firmware-metrics.md)). |
| `GaugeSample` | `time`, `GaugeId`, `reading`. `time` is supplied by the writer. |
| `ScrapeResult` | `time`, hub URL text, `succeeded`, `detail`. `detail` is empty on success. |

`GaugeId.text` for the firmware's living-room temperature line is `mijia_temperature_celsius{name="living-room",mac="A4:C1:38:02:83:F4"}`. The firmware copies label values in as-is and does not escape quotes ([firmware metrics](../research/firmware-metrics.md)). The id uses that raw text. It does not reorder labels.

### Application

| Type | Role |
| --- | --- |
| `ScrapeConfig` | `hubs: Seq[HubUrl]`, `periodMillis: Long`, `listenPort: Int`. No default period in this design. |
| `ExpositionParser` | Port. `parse(body: String): Either[String, Seq[ParsedGauge]]`. |
| `MetricsFetcher` | Port. `fetch(hub: HubUrl): FetchOutcome`. |
| `FetchOutcome` | `Fetched(body: String)` or `Failed(detail: String)`. An HTTP failure is this value, not a stored success. |
| `ReadingStore` | Port. `lastReading(id: GaugeId): Option[Double]`. `save(samples: Seq[GaugeSample], result: ScrapeResult): Unit`. |
| `ScrapePass` | One pass over `ScrapeConfig.hubs`. |
| `ScrapeLoop` | Repeating pass. `AutoCloseable`. |

`ScrapePass` and `ScrapeLoop` take collaborators in the constructor: config, fetcher, parser, store, and `java.time.Clock`. No service lookup.

### Adapters

| Type | Port | I/O |
| --- | --- | --- |
| `PrometheusTextParser` | `ExpositionParser` | None. |
| `HubMetricsScraper` | `MetricsFetcher` | `wvlet.uni.http.HttpSyncClient`. |
| `TimescaleReadingStore` | `ReadingStore` | `javax.sql.DataSource`. |
| `ReadingController` | None. HTTP edge. | Calls `ReadingStore`. |
| `PlatformServer` | None. Binds the router. | `Http.server`. `AutoCloseable`. |

## Scrape

`ScrapeLoop` calls `RxScheduler.blocking.scheduleAtFixedRate` ([Rx concurrency](https://wvlet.org/uni/rx/concurrency.md)). The documented example calls that method on `RxScheduler.default`. `default` on the JVM is a work-stealing pool. `HttpSyncClient.send` blocks. The blocking scheduler is the one the same page documents for blocking I/O, so the tick is scheduled there. `cancel` runs from `ScrapeLoop.close`.

A tick that arrives while a pass is running does not start another pass and does not cancel the pass. A skipped tick is not a scrape, so it stores nothing.

`ScrapePass` uses one `Clock.instant` for every row of that attempt. The exposition timestamp, if a future body has one, is not the stored time ([Timescale note](../research/timescale.md): the writer supplies `time`).

For each configured hub:

1. `MetricsFetcher.fetch`.
2. On `Failed`, `save` with no samples and `succeeded = false`.
3. On `Fetched`, `ExpositionParser.parse`.
4. On parse failure, `save` with no samples and `succeeded = false`. Do not keep a partial body.
5. On parsed gauges, load `lastReading` for each id. Keep a `GaugeSample` only when there is no stored reading or the parsed double is not equal to it. `save` those samples plus `succeeded = true`, even when the sample list is empty.

`save` is one transaction. A store failure throws. It is not reported as a successful scrape.

Gauges repeat the last value on the hub ([firmware metrics](../research/firmware-metrics.md)). Temperature, humidity, battery, weight, and RSSI stay put until the device changes them, so a repeated scrape does not insert. `mijia_reading_age_seconds` is recomputed on every GET, so that series inserts on every successful scrape. This design does not special-case it.

`NaN` never compares equal to itself. The hub's six families do not print `NaN`. A non-finite reading would insert on every scrape. That case is not given its own rule.

## Fetch limits

`HubUrl` is built only when all of these hold. Anything else is rejected at config construction and is not fetched.

- Scheme is `http`. `https` and every other scheme fail. The hub serves `GET /metrics` on port 80 ([firmware metrics](../research/firmware-metrics.md)).
- Path is exactly `/metrics`.
- No userinfo, no query, no fragment.
- Host is present. Port may be omitted.

The client is built once:

```scala
Http.client
  .withConnectTimeoutMillis(5000)
  .withReadTimeoutMillis(5000)
  .noRetry
  .newSyncClient
```

`withConnectTimeoutMillis` and `withReadTimeoutMillis` are the client configuration on [HTTP Client](https://wvlet.org/uni/http/client.md). Five seconds is both timeouts. `noRetry` is the same page: one `send` is one scrape result. The client is `bindInstance(...).onShutdown(_.close())`, the URL-fetcher wiring in [the Uni book](https://wvlet.org/uni/book.md) as copied in [uni-http.md](../research/uni-http.md).

`send` returns only 2xx. Any other status throws `HttpException`, or `HttpMaxRetryException` after retries. With `noRetry`, a retryable status still throws `HttpMaxRetryException` ([HTTP Client → Error Handling](https://wvlet.org/uni/http/client.md)). The fetcher catches those two and `java.io.IOException`. JDK `HttpTimeoutException` is an `IOException` ([HttpTimeoutException](https://docs.oracle.com/en/java/javase/25/docs/api/java.net.http/java/net/http/HttpTimeoutException.html)). The JVM sync backend is `JavaHttpChannel` on `java.net.http.HttpClient` ([HTTP Client → Platform Backends](https://wvlet.org/uni/http/client.md)). Any other exception propagates and is not stored as a success.

The fetcher does not read a `Location` header and does not send a second request. The client reference documents no redirect setting, so this code does not call one. JDK 25 `HttpClient.Builder.followRedirects` defaults to `NEVER` when the builder never sets a policy ([HttpClient.Builder](https://docs.oracle.com/en/java/javase/25/docs/api/java.net.http/java/net/http/HttpClient.Builder.html)). Whether `JavaHttpChannel` leaves that default was not checked in the Uni source. A 3xx that is not followed fails the scrape because it is not 2xx.

Body cap is 1 MiB, `1048576` bytes. `response.contentAsBytes` is documented on the client page. There is no documented client max-length, so the cap is applied to that array before UTF-8 decode and before parse. A longer array is `Failed`. The client may already have buffered it. Decode is UTF-8, the Prometheus text encoding ([exposition formats](https://prometheus.io/docs/instrumenting/exposition_formats/)). Invalid UTF-8 is `Failed`. The body is not stored.

`response.header("Content-Type")` must be `text/plain` with parameter `version=0.0.4`. That is the type the hub sends ([firmware metrics](../research/firmware-metrics.md)) and the Prometheus text type ([exposition formats](https://prometheus.io/docs/instrumenting/exposition_formats/)). A missing or different type is `Failed`, including OpenMetrics and protobuf. The header is not enough: the parser still has to accept the bytes.

## Parser

`PrometheusTextParser` accepts Prometheus text format `0.0.4` and rejects anything else ([exposition formats](https://prometheus.io/docs/instrumenting/exposition_formats/)). It must accept the living-room body quoted in [firmware metrics](../research/firmware-metrics.md).

HELP and TYPE lines are not samples. A sample is stored only when its TYPE is `gauge`. A missing TYPE is `untyped` in that spec, and it is not stored. A valid text body with no gauge samples is a successful scrape with an empty sample list. A body that is not text exposition fails the scrape.

Histogram, summary, counter, and OpenMetrics `# EOF` bodies are out of the hub contract. OpenMetrics and protobuf fail the parse. A counter inside otherwise valid Prometheus text does not fail the body; that sample is not a gauge, so it is not stored.

## Schema

Target database: `timescale/timescaledb-ha:pg18.7-ts2.32.2-oss`, from [timescale.md](../research/timescale.md). That image pre-creates the `timescaledb` extension. This process does not run DDL. Apply the statements below out of band. Missing tables fail the scrape; they do not create themselves.

`gauge_sample` is the statement in that note. `scrape_result` uses the same `CREATE TABLE ... WITH (tsdb.hypertable, tsdb.segmentby, tsdb.orderby)` shape ([create_hypertable reference](https://www.tigerdata.com/docs/reference/timescaledb/hypertables/create_hypertable), via the research note). Default chunk interval stays 7 days. No columnstore change beyond what that `WITH` clause already sets.

```sql
CREATE TABLE gauge_sample (
  time     TIMESTAMPTZ      NOT NULL,
  gauge_id TEXT             NOT NULL,
  value    DOUBLE PRECISION NULL
) WITH (
  tsdb.hypertable,
  tsdb.segmentby = 'gauge_id',
  tsdb.orderby = 'time DESC'
);

CREATE INDEX ON gauge_sample (gauge_id, time DESC);

CREATE TABLE scrape_result (
  time      TIMESTAMPTZ NOT NULL,
  hub_url   TEXT        NOT NULL,
  succeeded BOOLEAN     NOT NULL,
  detail    TEXT        NULL
) WITH (
  tsdb.hypertable,
  tsdb.segmentby = 'hub_url',
  tsdb.orderby = 'time DESC'
);

CREATE INDEX ON scrape_result (hub_url, time DESC);
```

`value` is the column name from the research note. The Scala field is `reading`. `detail` is a short reason: exception class, HTTP status, content type, body cap, UTF-8, or parse failure. It is not the body and not a password.

The repository uses `java.sql.PreparedStatement` only. Placeholders are `?`, the form in the JDK example ([PreparedStatement](https://docs.oracle.com/en/java/javase/25/docs/api/java.sql/java/sql/PreparedStatement.html)). The research note's `PREPARE ... $1` is the same idea on the server. The JDBC code does not concatenate values into SQL.

```sql
SELECT value
FROM gauge_sample
WHERE gauge_id = ?
ORDER BY time DESC
LIMIT 1

INSERT INTO gauge_sample (time, gauge_id, value)
VALUES (?, ?, ?)

INSERT INTO scrape_result (time, hub_url, succeeded, detail)
VALUES (?, ?, ?, ?)
```

Range reads add `time >= ? AND time < ?`, end exclusive, as in the research note. A page token adds `time > ?`. `LIMIT ?` is a parameter.

`TimescaleReadingStore.save` takes one connection from the `DataSource`, calls `setAutoCommit(false)` ([Connection](https://docs.oracle.com/en/java/javase/25/docs/api/java.sql/java/sql/Connection.html)), inserts the samples and the scrape result, then `commit`. On failure it `rollback` and rethrows. The connection is closed in `finally`. The wiring class is `org.postgresql.ds.PGSimpleDataSource` ([pgJDBC data sources](https://jdbc.postgresql.org/documentation/datasource/): the non-pooling implementation). No second pool library. Each call opens a connection. The scrape pass and a read request can each hold one.

A page token is the last returned `time` for that gauge or hub. Two rows of one series with the same `time` are not both returned across a page boundary. One pass inserts at most one row per gauge, and passes do not overlap, so that collision needs the same clock instant on two passes.

## Design bindings

`com.worxbend.chillmate.platform.ApiDesign.design` returns a `wvlet.uni.design.Design`. Classes take dependencies in the constructor. Business code does not call `Design` to look something up. That is the constructor rule on [Design](https://wvlet.org/uni/core/design.md). `bindImpl[A, B]` binds the port to the adapter as a singleton. `bindSingleton` is for the two classes that are not hidden behind a port.

This snippet and the Application table are the first design. They are kept as history. The code binds `config.ServerConfig`, not `ScrapeConfig`, and has no `ScrapePass` or `ScrapeLoop`. The live wiring is `ApiDesign.scala`.

```scala
Design.newDesign
  .bindInstance[ScrapeConfig](config)
  .bindInstance[javax.sql.DataSource](dataSource)
  .bindInstance[java.time.Clock](clock)
  .bindInstance[HttpSyncClient](syncClient)
  .onShutdown(_.close())
  .bindImpl[ExpositionParser, PrometheusTextParser]
  .bindImpl[MetricsFetcher, HubMetricsScraper]
  .bindImpl[ReadingStore, TimescaleReadingStore]
  .bindSingleton[ScrapePass]
  .bindSingleton[ScrapeLoop]
  .onStart(_.start())
  .bindSingleton[ReadingController]
  .bindSingleton[PlatformServer]
  .onStart(_.start())
```

`onStart` and `onShutdown` are lifecycle hooks on that same page. `ScrapeLoop` and `PlatformServer` implement `AutoCloseable`, so session end calls `close` ([Design → AutoCloseable Support](https://wvlet.org/uni/core/design.md)). `close` is idempotent: `cancel` and `stop` may run from a shutdown hook and again from the session.

`PlatformServer.start` builds the route table with `Router.of[ReadingController]` and serves the Design-built instance:

```scala
val router = Router.of[ReadingController]
val handler = RouterHandler.withControllers(router, controller)
Http.server.withPort(config.listenPort).withRxHandler(handler).start()
```

`Router.of[T]` only builds the table. The default `SimpleControllerProvider` needs a no-arg constructor. `RouterHandler.withControllers` registers the instance Design already built (REST server reference, Controller Provider, in [llms-full.txt](https://wvlet.org/uni/llms-full.txt)). Do not use the `DIControllerProvider` example on that page. That example is a service locator.

`Http.server` stays on the documented default bind, `127.0.0.1` ([REST server](https://wvlet.org/uni/http/server.md), defaults table). This design does not call `withHost` and does not add a credential. Do not add `uni-netty`.

Main calls `design.build[PlatformServer]`. `build` tears the session down when the block returns ([uni-http.md](../research/uni-http.md)). The block calls `awaitTermination()` on the server. The book uses `.start(_.awaitTermination())` ([llms-full.txt](https://wvlet.org/uni/llms-full.txt)). A JDK shutdown hook (`Runtime.addShutdownHook`) calls `PlatformServer.close` so the block can return and the session can close the HTTP client. That hook is JDK, not a Uni API.

Tests extend `wvlet.uni.test.UniTest` and replace a port with `bindInstance` on a stacked Design, the substitute rule in [uni-http.md](../research/uni-http.md).

## Read routes

`ReadingController` is the read API. Query parameters are primitive method parameters. A single case-class parameter would bind the body, not the query string ([REST server → Request Body](https://wvlet.org/uni/http/server.md)).

| Method | Path | Query parameters |
| --- | --- | --- |
| `queryGaugeSamples` | `GET /v1/gaugeSamples` | `gaugeId`, `start`, `end`, `pageSize` default `0`, `pageToken` default `""` |
| `queryScrapeResults` | `GET /v1/scrapeResults` | `hubUrl`, `start`, `end`, `pageSize` default `0`, `pageToken` default `""` |

`start` and `end` are ISO-8601 instants. `end` is exclusive. A missing required parameter, an unparseable instant, `start >= end`, a negative `pageSize`, or a `pageToken` that is not an instant returns `Response.badRequest` ([llms-full.txt](https://wvlet.org/uni/llms-full.txt) lists `Response.badRequest("message")`). No SQL runs in those cases. The token is the last `time` on the page, not a signed grant. A caller who can already hit the route can pass any instant in range.

`pageSize` of `0` means 500. A larger value is coerced to 1000. The page case classes use `derives Weaver`. Success is `Response.ok.withJsonContent(Weaver.toJson(...))`. JSON field names are the case class field names, as in the Weaver example `{"id":123,"name":"Alice"}` ([JSON](https://wvlet.org/uni/core/json.md), [HTTP Client → Example: REST Client](https://wvlet.org/uni/http/client.md)).

Returned fields:

- `GaugeSamplePage`: `gaugeSamples` (`time`, `gaugeId`, `reading`), `nextPageToken`.
- `ScrapeResultPage`: `scrapeResults` (`time`, `hubUrl`, `succeeded`, `detail`), `nextPageToken`.

`nextPageToken` is `""` when the page is the last one. The token is only a continuation cursor. It is not an authorization grant.

These paths are not AIP-136 custom methods. AIP-136 requires a `:` verb suffix ([AIP-136](https://google.aip.dev/136), summarized in [aip-136.md](../research/aip-136.md)). Uni treats `:name` as a path parameter ([REST server → Path Parameters](https://wvlet.org/uni/http/server.md)). The collection segments `gaugeSamples` and `scrapeResults` do follow AIP-122: plural, camelCase, ASCII ([AIP-122](https://google.aip.dev/122)). Pagination is on the first version of these methods because adding it later is a breaking change ([AIP-158](https://google.aip.dev/158)). The wire names are the Scala field names above, not proto `page_size`.

## Not in this design

- No frontend, no Scala.js module, no Vite build. That is a separate service ([uni-frontend.md](../research/uni-frontend.md)).
- No Docker Compose file. The image pin lives in the Timescale note.
- No in-process DDL and no migration library.
- No PostgreSQL driver version. Pin it in `platform/build.mill` when the module is created.
- No `uni-netty`, no ZIO, no Cats, no RPC router. RPC is a different wire format ([uni-frontend.md](../research/uni-frontend.md)).
- No special case that drops `mijia_reading_age_seconds`.
- `JavaHttpChannel` source was not read, so the JDK redirect default is not verified inside Uni.
- The sync client has no documented body cap, so a hostile hub can force a buffer larger than 1 MiB before the fetcher rejects the array.
