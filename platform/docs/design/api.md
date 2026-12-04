# HTTP API v1

The wire contract is [`openapi.yaml`](openapi.yaml) (OpenAPI 3.1). This page is the behavior in sentences. If the two disagree, `openapi.yaml` wins.

The API is a resource-oriented HTTP JSON API. Any consumer may call it. It is not a backend for one screen. There is no `/dashboard`, no `/latest-for-ui`, and no verb path except the one custom method below.

## Access

v1 has no authentication. The firmware `GET /metrics` endpoint has none. See `platform/docs/research/firmware-metrics.md`. This service binds to a loopback interface. That bind is the access boundary.

v1 defines no OAuth flow, no API key, and no other credential. `security` in the OpenAPI document is an empty list on purpose. Do not add a scheme in a client.

A process that listens on a non-loopback address breaks the assumption. Every method is then open to that network. That includes hub deletion and the server-side fetch in `:scrape`.

## Resources

| Resource | Name pattern | Who writes it | Methods |
| --- | --- | --- | --- |
| Hub | `hubs/{hub}` | Client. It is configuration. | List, Get, Create, Update, Delete |
| Sensor | `hubs/{hub}/sensors/{sensor}` | Scraper, when a sample line is stored | List, Get |
| Sample | `hubs/{hub}/sensors/{sensor}/samples/{sample}` | Scraper | List, Get |
| Scrape | `hubs/{hub}/scrapes/{scrape}` | Scraper | List, Get, and `POST ...:scrape` |

Relative names have no leading slash and no version. The HTTP path is `/v1/` plus the relative name. `name` on the JSON object is the relative name. There is no separate `id` field and no self link.

Collection identifiers are plural: `hubs`, `sensors`, `samples`, `scrapes`.

Path variables are the id segment (`hub`, `sensor`, `sample`, `scrape`). They are not the full resource name.

Clients cannot `POST` a sample. Clients cannot `POST` a scrape except through `:scrape`. A method that this contract does not list, on a path it does list, returns `405` with `Allow` and a problem body. Any other path returns `404` with a problem body.

List and Get never contact the hub device. Only `POST /v1/hubs/{hub}:scrape` does.

## Current gauge versus history

Get on a sensor returns `latest_samples`: the newest stored `Sample` for each metric that has one. The element schema is `Sample`, the same schema as the samples collection. A consumer does not scan history to read the current gauge.

History stays on the samples collection.

`latest_samples` omits a metric the sensor has never stored. Order is the firmware family order: temperature, humidity, battery, weight, RSSI, reading age.

`mijia_reading_age_seconds` is the number stored at scrape time. It does not tick when the client gets the sensor. The firmware recomputes age on each `GET /metrics`. This API does not. Use `observed_at` to judge staleness.

A missing line on a later scrape does not delete the previous sample. A sensor that drops out of one exposition is not deleted. Two scrapes may store the same gauge number. A scrape is not a new sensor event. Source: `platform/docs/research/firmware-metrics.md`.

## Identifiers

Hub id (`hub_id`, and the `{hub}` segment): 4 to 63 characters, `^[a-z][a-z0-9-]{2,61}[a-z0-9]$`. Lowercase. This is the user-specified id from AIP-133. AIP-122 says ids should use DNS characters and should not use uppercase.

Sensor id: if the Prometheus `name` label matches the hub id pattern, that label is the id (`living-room`). Otherwise the server assigns `s` plus 20 lowercase hex digits and reuses it for the same hub, display name, and MAC. `display_name` is the raw `name` label. `mac` is the raw `mac` label. The resource field is not called `name`, because `name` is the resource name (AIP-122).

Sample id and scrape id: 20 characters, `^[a-z0-9]{20}$`, server-assigned. Clients must not parse them.

A well-formed id that is absent is `404`. An id that fails the pattern is `400`, not `404`.

## Hub writes

Create: `POST /v1/hubs?hub_id={hub_id}` with a JSON body that has only `metrics_url`. `hub_id` is a query parameter, as AIP-133 states for REST. `name` in the body is rejected. Success is `201` and `Location` is the HTTP path (`/v1/hubs/hall`), not the relative name. A later GET sees the hub.

Update: `PATCH /v1/hubs/{hub}`. The only writable field is `metrics_url`. `update_mask` is optional (AIP-134). Omitted means every populated writable field. Empty mask, or an omitted mask with `{}`, is a no-op and returns the hub. `*` replaces mutable fields and does not clear `name`, `create_time`, or `update_time`. Any other mask is `400`. Unknown body fields are rejected. There is no create-on-update. Success is `200` and the full hub.

Delete: `DELETE /v1/hubs/{hub}`. Success is `204` and an empty body. A missing hub is `404`. A second delete is `404`. The hub stays gone.

If the hub has any sensor, sample, or scrape, and `force` is omitted or `false`, the call is `FAILED_PRECONDITION` (HTTP 400). AIP-135 requires that code when children exist. `force=true` deletes the hub and those children in one commit. The delete is permanent. There is no undelete.

`metrics_url` is an absolute `http` URL. Parsed path is `/metrics`. No userinfo, no query, no fragment. Scheme is lowercase. Host is a name, an IPv4 address, or a bracketed IPv6 literal. Port, if set, is 1 through 65535. The server fetches this URL on `:scrape` and does not follow redirects. v1 has no host allow-list. A caller who can reach the loopback port can point that fetch at any such URL.

Request bodies are at most 4096 bytes. Larger is `413`. A body requires `Content-Type: application/json` or `application/json; charset=utf-8`. Anything else is `415`. JSON is UTF-8. Invalid UTF-8 is `400`.

## Scrape

`POST /v1/hubs/{hub}:scrape`

Custom method, AIP-136. The colon is the custom verb. POST is required because the call has side effects. Clients send a literal colon. The server accepts `%3A` as the same method. The body is omitted or `{}`. Any field is `400`.

The response is the Scrape resource. `201` means the scrape record was stored. It does not mean the gauges changed. Read `state`.

| `state` | Meaning |
| --- | --- |
| `SUCCEEDED` | Samples committed. `error_code` is absent. `sample_count` may be 0. |
| `FAILED` | Nothing from this scrape was committed. `error_code` is set. Counts are 0. |

`error_code` values:

| Code | When |
| --- | --- |
| `UPSTREAM_UNAVAILABLE` | No HTTP status. Timeout, DNS, or connection failure. Connect budget 5 seconds. Read budget 10 seconds. |
| `UPSTREAM_STATUS` | An HTTP status other than 200, including a redirect. Redirects are not followed. |
| `EXPOSITION_INVALID` | Body, content type, or parse failure. See below. |
| `SENSOR_CONFLICT` | A sensor id on this hub is already stored with a different MAC. |

`error_detail` is one short sentence, at most 256 characters. No stack, no SQL, no exposition text. Clients must not parse it.

The upstream `Content-Type` must start with `text/plain`. The firmware value is `text/plain; version=0.0.4` with no charset. `# HELP` and `# TYPE` are not samples. A metric name outside the six families is skipped. These lines fail the whole scrape, with no partial write: a sample missing `name` or `mac`, a label containing a quote, a backslash, or a newline, a display name over 128 characters, a MAC over 64 characters, a body over 1048576 bytes, or any other parse failure.

All samples in one scrape share one `observed_at`. That timestamp is the scraper clock. The exposition has no timestamp.

`metrics_url` on the scrape is the URL that was fetched. A later hub update does not rewrite it.

The call is synchronous. There is no `202`.

## Samples list

`GET /v1/hubs/{hub}/sensors/{sensor}/samples`

Query parameters: `metric`, `interval_start`, `interval_end`, `page_size`, `page_token`. All are optional.

`interval_start` is inclusive. `interval_end` is exclusive. The comparison field is `observed_at`. If the end is earlier than the start, the call is `400`. Equal bounds are an empty range and return no rows. This matches the half-open range in `platform/docs/research/timescale.md`. That note is storage research, not a second API.

Order: `observed_at` ascending, then metric name ascending, then sample id ascending.

A missing hub or sensor is `404`, not an empty page.

## Pagination

Every list takes `page_size` and `page_token` and returns `next_page_token` (AIP-132, AIP-158).

Omitted `page_size`, or `0`, means 50. Above 1000 is coerced to 1000. Negative, fractional, or non-integer is `400`. The default may change later. The maximum 1000 will not shrink in v1.

`page_token` is opaque and URL-safe. It is not a credential. Clients must not decode it. Changing any list argument other than `page_size` from the call that issued the token is `400`. A new `page_size` is honored.

`next_page_token` is set only when another page exists. On the last page the field is omitted. It is never `""`. AIP-132 says the field must not be set on the last page. AIP-158 says the field must be empty. v1 follows AIP-132. Clients treat a missing field as the end.

List order:

| List | Order |
| --- | --- |
| Hubs | Hub id ascending |
| Sensors | Sensor id ascending |
| Samples | `observed_at`, metric, sample id, all ascending |
| Scrapes | `started_at` descending, then scrape id descending |

An unknown query parameter is `400`.

## Errors

Errors are `application/problem+json` (RFC 9457). Members: `type`, `title`, `status`, `detail`, `instance`, `code`, and sometimes `errors`. `status` matches the HTTP status. `title` is stable for a type. Do not parse `detail`.

`type` is a tag URI (RFC 4151). v1 has no public host to serve HTML for it. Do not fetch `type`. `instance` is `urn:chillmate:request:{request_id}`. It is not a route.

| HTTP | `code` | When |
| --- | --- | --- |
| 400 | `INVALID_ARGUMENT` | Bad id, bad JSON, bad timestamp, bad page, inverted interval, bad mask |
| 400 | `FAILED_PRECONDITION` | Delete while children exist and `force` is not true |
| 404 | `NOT_FOUND` | Missing resource or missing parent |
| 409 | `ALREADY_EXISTS` | `hub_id` already used |
| 409 | `ABORTED` | Same idempotency key still running |
| 413 | `PAYLOAD_TOO_LARGE` | Body over 4096 bytes |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | Body without JSON content type |
| 422 | `IDEMPOTENCY_KEY_REUSED` | Same key, different request bytes |
| 500 | `INTERNAL` | Service failure. No scrape and no hub write committed |

HTTP mappings for the `google.rpc.Code` names are the comments in `google/rpc/code.proto`. `IDEMPOTENCY_KEY_REUSED`, `PAYLOAD_TOO_LARGE`, and `UNSUPPORTED_MEDIA_TYPE` are not `google.rpc.Code` values. Their HTTP status is the one in the table. `413` and `415` are RFC 9110.

`errors[]` uses `pointer` (RFC 6901) for a JSON body field, or `parameter` for a query, path, or header. The body does not echo `metrics_url`. No problem body contains a stack trace, SQL, an exception class, an upstream body, or an idempotency key.

Every response includes `X-Request-Id`. A valid request header matching `^[A-Za-z0-9._-]{1,128}$` is echoed. Otherwise the server generates one. An invalid incoming value is ignored, not rejected.

`Accept` is ignored. Success is `application/json`. Errors are `application/problem+json` even when `Accept` omitted it (RFC 9457 allows that).

Lists, hubs, sensors, and scrapes send `Cache-Control: no-store`. A single sample sends `Cache-Control: private, max-age=31536000, immutable` because a sample does not change.

## Idempotency

`POST /v1/hubs` and `POST /v1/hubs/{hub}:scrape` accept an optional `Idempotency-Key`. The value is a lowercase UUID. The header is not required.

The server stores the key with the method, path, raw query, and raw body. The store write and the side effect commit together. TTL is 24 hours from receipt. The server does not canonicalize the query. Retries must repeat the same bytes. For `:scrape`, do not switch between "no body" and `{}`.

| Situation | Result |
| --- | --- |
| First time | Run the call. Store status and body. |
| Retry, same bytes, finished | Replay the stored status and body. No second side effect. |
| Retry while the first is running | `409` `ABORTED` |
| Same key, different bytes | `422` |

v1 has no caller identity, so the key is process-wide. Anyone on the loopback port who can read the key can replay it. Without a key, creating a hub is safe to retry only if this client treats `ALREADY_EXISTS` for that `hub_id` as "already created" and then GETs the hub. Without a key, scraping again stores another scrape.

The behavior matches `designing-apis/references/rest-operations.md`. AIP-155 was not used.

## Timestamps

RFC 3339 `date-time` with a timezone offset (section 5.6). `T` and `Z` are uppercase. That section allows a profile to require uppercase. The service writes UTC and `Z`. Clients may send `Z` or a numeric offset. A seconds field of 60 is rejected. The RFC 3339 grammar allows a leap second. This API does not. Fractional seconds are allowed on input. Comparison is by instant.

`create_time` and `update_time` are server fields on hubs. They are not taken from AIP-148. That AIP was not used.

## JSON

Field names are `snake_case`, matching AIP request fields (`page_size`, `hub_id`, `update_mask`). The in-process interface skill prefers `camelCase`. This HTTP API does not.

Request objects reject unknown fields. Response objects may gain fields. Clients must ignore unknown response fields.

Metric names, and the units in those names:

| `metric` | Number |
| --- | --- |
| `mijia_temperature_celsius` | Decimal. May be negative. |
| `mijia_humidity_percent` | Decimal. |
| `mijia_battery_percent` | Whole number. |
| `mijia_weight_kilograms` | Decimal. |
| `mijia_rssi_dbm` | Whole number. May be negative. |
| `mijia_reading_age_seconds` | Whole number. |

There is no unit field. The service does not clamp to a physical range. Integer metrics are JSON numbers. Clients must accept `87` and `87.0`.

## Examples

Values are the living-room line from `firmware/test/test_native/test_report.cpp`, as quoted in `platform/docs/research/firmware-metrics.md`. The hub id `hall` is configuration, not a firmware field.

### List hubs

`GET /v1/hubs?page_size=50`

```json
{
  "hubs": [
    {
      "name": "hubs/hall",
      "metrics_url": "http://192.168.1.50/metrics",
      "create_time": "2026-12-02T15:00:00Z",
      "update_time": "2026-12-02T15:00:00Z"
    }
  ]
}
```

### Create hub

`POST /v1/hubs?hub_id=hall`

```json
{ "metrics_url": "http://192.168.1.50/metrics" }
```

`201`, `Location: /v1/hubs/hall`

```json
{
  "name": "hubs/hall",
  "metrics_url": "http://192.168.1.50/metrics",
  "create_time": "2026-12-02T15:00:00Z",
  "update_time": "2026-12-02T15:00:00Z"
}
```

### Get hub

`GET /v1/hubs/hall`

Response body: the hub object above. `200`.

### Update hub

`PATCH /v1/hubs/hall?update_mask=metrics_url`

```json
{ "metrics_url": "http://192.168.1.51/metrics" }
```

`200`

```json
{
  "name": "hubs/hall",
  "metrics_url": "http://192.168.1.51/metrics",
  "create_time": "2026-12-02T15:00:00Z",
  "update_time": "2026-12-02T16:00:00Z"
}
```

### Delete hub

`DELETE /v1/hubs/hall?force=true`

`204`. Empty body.

Without `force`, when children exist, `400`:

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

### Scrape hub

`POST /v1/hubs/hall:scrape`

No body. `201`, `Location: /v1/hubs/hall/scrapes/b2c3d4e5f67890123456`

```json
{
  "name": "hubs/hall/scrapes/b2c3d4e5f67890123456",
  "state": "SUCCEEDED",
  "started_at": "2026-12-02T15:04:04Z",
  "finished_at": "2026-12-02T15:04:05Z",
  "metrics_url": "http://192.168.1.50/metrics",
  "http_status": 200,
  "sensor_count": 1,
  "sample_count": 6
}
```

Same call when the hub does not answer. Still `201`:

```json
{
  "name": "hubs/hall/scrapes/c3d4e5f6789012345678",
  "state": "FAILED",
  "started_at": "2026-12-02T15:10:00Z",
  "finished_at": "2026-12-02T15:10:05Z",
  "metrics_url": "http://192.168.1.50/metrics",
  "sensor_count": 0,
  "sample_count": 0,
  "error_code": "UPSTREAM_UNAVAILABLE",
  "error_detail": "Connection to the hub timed out."
}
```

### List sensors

`GET /v1/hubs/hall/sensors?page_size=50`

`200`. `sensors` is an array of the sensor object in the next section. `next_page_token` is omitted on the last page.

### Get sensor

`GET /v1/hubs/hall/sensors/living-room`

```json
{
  "name": "hubs/hall/sensors/living-room",
  "display_name": "living-room",
  "mac": "A4:C1:38:02:83:F4",
  "latest_samples": [
    {
      "name": "hubs/hall/sensors/living-room/samples/a1b2c3d4e5f678901234",
      "metric": "mijia_temperature_celsius",
      "value": 23.4,
      "observed_at": "2026-12-02T15:04:05Z",
      "scrape": "hubs/hall/scrapes/b2c3d4e5f67890123456"
    },
    {
      "name": "hubs/hall/sensors/living-room/samples/a1b2c3d4e5f678901235",
      "metric": "mijia_humidity_percent",
      "value": 46.7,
      "observed_at": "2026-12-02T15:04:05Z",
      "scrape": "hubs/hall/scrapes/b2c3d4e5f67890123456"
    },
    {
      "name": "hubs/hall/sensors/living-room/samples/a1b2c3d4e5f678901236",
      "metric": "mijia_battery_percent",
      "value": 87,
      "observed_at": "2026-12-02T15:04:05Z",
      "scrape": "hubs/hall/scrapes/b2c3d4e5f67890123456"
    },
    {
      "name": "hubs/hall/sensors/living-room/samples/a1b2c3d4e5f678901237",
      "metric": "mijia_weight_kilograms",
      "value": 71.5,
      "observed_at": "2026-12-02T15:04:05Z",
      "scrape": "hubs/hall/scrapes/b2c3d4e5f67890123456"
    },
    {
      "name": "hubs/hall/sensors/living-room/samples/a1b2c3d4e5f678901238",
      "metric": "mijia_rssi_dbm",
      "value": -70,
      "observed_at": "2026-12-02T15:04:05Z",
      "scrape": "hubs/hall/scrapes/b2c3d4e5f67890123456"
    },
    {
      "name": "hubs/hall/sensors/living-room/samples/a1b2c3d4e5f678901239",
      "metric": "mijia_reading_age_seconds",
      "value": 12,
      "observed_at": "2026-12-02T15:04:05Z",
      "scrape": "hubs/hall/scrapes/b2c3d4e5f67890123456"
    }
  ]
}
```

### List samples

`GET /v1/hubs/hall/sensors/living-room/samples?metric=mijia_temperature_celsius&interval_start=2026-12-02T15:00:00Z&interval_end=2026-12-02T16:00:00Z&page_size=1`

```json
{
  "samples": [
    {
      "name": "hubs/hall/sensors/living-room/samples/a1b2c3d4e5f678901234",
      "metric": "mijia_temperature_celsius",
      "value": 23.4,
      "observed_at": "2026-12-02T15:04:05Z",
      "scrape": "hubs/hall/scrapes/b2c3d4e5f67890123456"
    }
  ],
  "next_page_token": "Af9k2QmL8s"
}
```

`next_page_token` in this example is opaque. It is not a format.

### Get sample

`GET /v1/hubs/hall/sensors/living-room/samples/a1b2c3d4e5f678901234`

Response body: the sample object inside the list example. `200`.

### List scrapes

`GET /v1/hubs/hall/scrapes?page_size=50`

```json
{
  "scrapes": [
    {
      "name": "hubs/hall/scrapes/b2c3d4e5f67890123456",
      "state": "SUCCEEDED",
      "started_at": "2026-12-02T15:04:04Z",
      "finished_at": "2026-12-02T15:04:05Z",
      "metrics_url": "http://192.168.1.50/metrics",
      "http_status": 200,
      "sensor_count": 1,
      "sample_count": 6
    }
  ]
}
```

### Get scrape

`GET /v1/hubs/hall/scrapes/b2c3d4e5f67890123456`

Response body: the scrape object above. `200`. Samples are not embedded. The sample's `scrape` field is the exact link.

### Problem, shared shape

`GET /v1/hubs?page_size=-1`

`400`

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

Each operation in `openapi.yaml` has its own response example, including the error cases that operation can return.

## Departures

These are deliberate.

| Rule | Why |
| --- | --- |
| Path variables are id segments, not one `name` variable (AIP-131, AIP-136). | The required custom path is `/v1/hubs/{hub}:scrape`. |
| Create and update bodies are the writable field only. `name` is rejected, not ignored (AIP-133). | Stops a client from thinking it set the resource name. Unknown fields are rejected. |
| Delete success is `204` with no JSON body, not `{}`. | Empty success. AIP-135's response is Empty. |
| `:scrape` returns the Scrape resource, including `FAILED`, with `201`. | The method's result is that resource. `201` means the record exists. |
| Sample list adds `metric`, `interval_start`, and `interval_end`. | Required filters. AIP-132 says a list should not add other optional fields. |
| Last page omits `next_page_token` instead of sending `""`. | AIP-132 must-not-set. AIP-158's empty string is not used. |
| No authentication. | Firmware `/metrics` has none, and the service binds to loopback. |
| JSON names are `snake_case`. | AIP field names. Not the camelCase in-process skill. |

## Not in v1

No OAuth and no API key. No rate limit and no `429`. A tight scrape loop can fill storage. The firmware repeats the last gauge, so the loop still writes rows. No CORS headers. A browser page on another origin cannot call this API. No liveness or readiness path. No `order_by`. No schedule resource. A timer that calls `:scrape` is outside this contract. No ETag. No host allow-list on `metrics_url`.

`Deprecation` and `Sunset` are not sent while v1 is the only major version. A break is `/v2/`.

## Sources

| Claim | Source |
| --- | --- |
| Resource names, `name`, plural collections, lowercase ids | https://google.aip.dev/122 |
| Get and List required. One schema when the resource is returned. Standard methods are Get, List, Create, Update, Delete. | https://google.aip.dev/121 |
| Get | https://google.aip.dev/131 |
| List, `page_size`, `page_token`, `next_page_token` | https://google.aip.dev/132 |
| Create, `hub_id` as a query parameter, duplicate is `ALREADY_EXISTS` | https://google.aip.dev/133 |
| Update, PATCH, `update_mask` | https://google.aip.dev/134 |
| Delete, `force`, `FAILED_PRECONDITION` when children exist, `404` when missing | https://google.aip.dev/135 |
| Custom method `:scrape`, POST because of side effects | https://google.aip.dev/136 |
| Opaque page tokens, coerce `page_size`, negative is `INVALID_ARGUMENT` | https://google.aip.dev/158 |
| Local notes for those AIP pages, including the `next_page_token` split | `platform/docs/research/aip-136.md` |
| HTTP status for `google.rpc.Code` | https://github.com/googleapis/googleapis/blob/master/google/rpc/code.proto |
| Problem details | https://www.rfc-editor.org/rfc/rfc9457 |
| Tag URIs | https://www.rfc-editor.org/rfc/rfc4151 |
| `date-time` | https://www.rfc-editor.org/rfc/rfc3339#section-5.6 |
| URI syntax | https://www.rfc-editor.org/rfc/rfc3986 |
| JSON Pointer | https://www.rfc-editor.org/rfc/rfc6901 |
| `413`, `415` | https://www.rfc-editor.org/rfc/rfc9110 |
| Gauge names, labels, repeated values, no timestamp, no auth | `platform/docs/research/firmware-metrics.md` |
| Half-open time range used for `interval_end` | `platform/docs/research/timescale.md` |
| Idempotency-Key table | `/home/worxbend/.agents/skills/designing-apis/references/rest-operations.md` |
| Reject unknown request fields. Do not add a second auth system. | `/home/worxbend/.agents/skills/api-security-best-practices/SKILL.md` |

Quoted AIP keyword strength is the Guidance text on those pages. A **should** is not a **must**. Changelog dates are not repeated here. They are on the pages and in `platform/docs/research/aip-136.md` for the six pages that note lists.

## Not checked

No server implements this contract. `designing-apis/scripts/check_openapi.py` was not run. Spectral was not run. Examples were not sent to a live process. The YAML was not loaded by a parser in this pass. AIP-148, AIP-151, AIP-155, AIP-164, and AIP-193 were not used as design rules. Uni types are not part of this HTTP contract. The scrape parser was not run against a captured `/metrics` body. The firmware note quotes the native test's expected string, not a live HTTP capture.
