# API review

The wire contract is `openapi.yaml`. `api.md` is the same contract in sentences. `backend.md` is not that contract. It is a second API. Where those two disagree, a client cannot implement one document and satisfy the other.

Checked 2026-12-02 against `api.md`, `openapi.yaml`, `backend.md`, `frontend.md`, `platform/docs/research/aip-136.md`, the live text of [AIP-133](https://google.aip.dev/133), [AIP-136](https://google.aip.dev/136), and [AIP-158](https://google.aip.dev/158), [RFC 9110](https://www.rfc-editor.org/rfc/rfc9110) sections 10.2.1, 15.1, and 15.5.5–15.5.6, [Uni REST server](https://wvlet.org/uni/http/server.md) Path Parameters, and [Uni HTTP client](https://wvlet.org/uni/http/client.md). No server was run. The YAML was not loaded by a parser.

## Findings

### 1. Colon method is the wire path, and it is not a Uni route template

`POST /v1/hubs/{hub}:scrape` matches AIP-136: colon, then the verb, POST because the call has side effects ([AIP-136](https://google.aip.dev/136)). `openapi.yaml` path `"/v1/hubs/{hub}:scrape"` and `api.md` heading `Scrape` say that. `{hub}` is the id segment, not a field named `name`. That break of the AIP-136 **must** ("the parameter for the resource's name **must** be called `name`") is already in `api.md` Departures. The HTTP path is still `/v1/hubs/hall:scrape`. That part holds.

Uni path templates do not treat that colon as a verb. [REST server → Path Parameters](https://wvlet.org/uni/http/server.md) uses `:paramName` for a path segment (`/users/:id`). `backend.md` heading `Read routes` therefore drops the custom method and publishes two other paths: `GET /v1/gaugeSamples` and `GET /v1/scrapeResults`. Those paths are not in `openapi.yaml`. `:scrape` is not on them.

Fix: keep one scrape operation, `POST /v1/hubs/{hub}:scrape`. Do not register it as `@Endpoint(..., "/v1/hubs/:hub:scrape")`. Match the decoded path in the handler. The same Uni page documents `request.path` match for that. Delete the two backend routes as an API. They are not a second version of this contract.

### 2. Pagination in `backend.md` drops rows the API says exist

`api.md` heading `Pagination` and the list operations in `openapi.yaml` agree with each other. Omitted `page_size` or `0` means 50. Above 1000 is coerced to 1000. Negative is `INVALID_ARGUMENT`. `next_page_token` is omitted on the last page, `minLength: 1`, never `""`. AIP-132 says the field **must not** be set on the last page. AIP-158 says it **must** be empty and that this is the only end signal. The AIP-158 example comment also says omission means no further page. v1 picks omission and says so. That split is not a defect.

`backend.md` heading `Read routes` and heading `Schema` are a different rule:

- `pageSize` of `0` means 500, not 50.
- `nextPageToken` is `""` on the last page.
- The token is the last `time`. The next query is `time > ?`.
- "Two rows of one series with the same `time` are not both returned across a page boundary."

`api.md` heading `Scrape` says every sample in one scrape shares one `observed_at`. List order is `observed_at`, then metric, then sample id (`api.md` heading `Samples list`). A cursor of `time` alone skips the rest of that timestamp. The page looks finished, or short, while rows exist.

Fix: do not implement the API cursor as a timestamp. The opaque token is the full sort key: samples `(observed_at, metric, sample id)`, scrapes `(started_at, scrape id)`. Return every matching row once. Omit `next_page_token` on the last page. Default page size stays 50.

### 3. Outbound fetch does not enforce the URL rules it states

`api.md` heading `Hub writes` and `MetricsUrl` in `openapi.yaml` restrict the URL: `http` only, parsed path `/metrics`, no userinfo, no query, no fragment, no redirect. The pattern `^http://[^/?#@\s]+/metrics$` is a fast reject. The parsed-URI rules are also normative. That grammar holds for `@`, `?`, `#`, and a path that is not `/metrics` (`/` is excluded from the host class, so `http://host/other/metrics` does not match).

No host allow-list is declared (`api.md` heading `Not in v1`, `MetricsUrl` description). The example hub is `http://192.168.1.50/metrics`. A private-range ban would reject the example. That declaration is not a defect.

Three controls the contract does state are not enforced by the fetch design:

- Redirects. `openapi.yaml` `scrapeHub` says a 3xx is `UPSTREAM_STATUS` and redirects are not followed. [HTTP Client](https://wvlet.org/uni/http/client.md) documents no redirect setting. `backend.md` heading `Fetch limits` does not call one, and it says `JavaHttpChannel` was not read. JDK `followRedirects` default `NEVER` is not evidence about that class. If the channel follows a 302, the second request leaves `/metrics` and the no-userinfo rule. `send` then returns the final 2xx (`HTTP Client` → Error Handling), so the scrape is stored as `SUCCEEDED` instead of `UPSTREAM_STATUS`.
- Body cap. The contract cap is 1048576 bytes (`openapi.yaml` `scrapeHub`). `contentAsBytes` is the whole body (`HTTP Client` → Response Handling). `backend.md` heading `Not in this design` says a hostile hub can force a larger buffer before the array is rejected. `sendStreaming` on the same client page is the chunk read. Stop at 1048576 and do not decode the rest.
- Read budget. `api.md` heading `Scrape` and `openapi.yaml` `scrapeHub` say 10 seconds. `backend.md` heading `Fetch limits` sets `withReadTimeoutMillis(5000)`. A hub that answers in 7 seconds is `UPSTREAM_UNAVAILABLE` in one document and a stored scrape in the other.

Fix: one outbound policy in both docs. Connect 5 seconds, read 10 seconds, one request, no second connection on a 3xx, stop reading at 1048576. Do not cite the JDK redirect default until `JavaHttpChannel` is read. If that class follows redirects, this client cannot implement `:scrape`.

### 4. `405` is not a problem document, and `404` is cacheable

`api.md` heading `Resources` says an unsupported method on a known path returns `405` with `Allow` and a problem body. [RFC 9110 section 10.2.1](https://www.rfc-editor.org/rfc/rfc9110#section-10.2.1) and [section 15.5.6](https://www.rfc-editor.org/rfc/rfc9110#section-15.5.6) require `Allow` on `405`. The error table in `api.md` heading `Errors` has no `405` row. `Problem.type` and `Problem.code` in `openapi.yaml` have no method-not-allowed value. No operation response is `405`. `openapi.yaml` wins over `api.md`, so the `405` sentence is not in the winning contract.

`404` and `405` are heuristically cacheable ([RFC 9110 section 15.1](https://www.rfc-editor.org/rfc/rfc9110#section-15.1) and [section 15.5.5](https://www.rfc-editor.org/rfc/rfc9110#section-15.5.5)). Success responses for lists, hubs, sensors, and scrapes set `Cache-Control: no-store` (`openapi.yaml` `CacheControlNoStore`). The shared problem responses (`BadRequest`, `NotFound`, and the rest under `components.responses`) do not. A cached `GET` `404` for `/v1/hubs/hall` still misses after `POST /v1/hubs?hub_id=hall`. That breaks the create rule "a later GET sees the hub" (`api.md` heading `Hub writes`, `openapi.yaml` `createHub`).

Idempotency replay stores status and body (`api.md` heading `Idempotency`) and does not say `Content-Type` is replayed. A replayed problem body sent as `application/json` is not the `application/problem+json` contract.

Fix: add one `405` response, `Allow`, `Cache-Control: no-store`, and a problem `type` / `code` for method not allowed. Put `Cache-Control: no-store` on every problem response for a hub, sensor, scrape, or list. Replay status, `Content-Type`, and body together.

The problem shape that is specified holds. `application/problem+json`, `status` matches the HTTP status, tag `type` that clients must not fetch, no stack, no SQL, no exception class, no upstream body, and no idempotency key in the problem body (`api.md` heading `Errors`, `openapi.yaml` `Problem` and the `metricsUrl` example). `500` `detail` is a fixed sentence.

### 5. Unknown, empty, and unchanged are split across the two docs

On the wire contract these states stay distinct:

- A metric never stored is absent from `latest_samples`. The array itself is never empty (`openapi.yaml` `Sensor`, `minItems: 1`). A missing value is not `0` and not `null`.
- A missing hub or sensor is `404`, not an empty page (`api.md` heading `Samples list`).
- Equal interval bounds are an empty page. An inverted interval is `400`.
- `SUCCEEDED` with `sample_count` 0 omits `error_code`. `FAILED` sets `error_code` and commits nothing (`api.md` heading `Scrape`).
- `http_status` is omitted when no status was received. The schema minimum is 100, so `0` is not a stand-in (`openapi.yaml` `Scrape`).
- `error_detail` is omitted on success. `minLength: 1` rejects `""`.

`openapi.yaml` `Sample` says a repeated number is still a new sample. `api.md` heading `Not in v1` says a tight scrape loop still writes rows because the firmware repeats the last gauge.

`backend.md` heading `Scrape` does the opposite. It stores a sample only when there is no prior reading or the double is not equal. Unchanged temperature is then the same stored state as "no sample this pass": `succeeded = true` and an empty sample list. A client cannot tell "still 23.4" from "the exposition had no gauge."

`backend.md` heading `Parser` drops a sample whose TYPE is missing (`untyped`) and still succeeds. `openapi.yaml` `scrapeHub` does not. A known family line without a TYPE is a stored sample there, not an empty success.

`backend.md` heading `Domain` says `detail` is empty on success. The column is `TEXT NULL` (heading `Schema`). Empty string and absent are the two states `error_detail` refuses to collapse.

`backend.md` heading `Schema` also says `detail` is the exception class, the HTTP status, the content type, or the parse failure. `queryScrapeResults` returns that field. `api.md` heading `Errors` bans an exception class on problem bodies only. `error_detail` bans a stack, SQL, and exposition text, and does not ban the class (`api.md` heading `Scrape`, `openapi.yaml` `Scrape`). A fetcher that copies the exception into `error_detail` meets the scrape sentence and breaks the problem-body rule. [HTTP Client → Error Handling](https://wvlet.org/uni/http/client.md) puts the upstream body on `HttpException`. That body must not be copied. The class name must not be copied either.

Fix: store a repeated gauge as a new sample. Do not skip equal doubles. On success, leave `error_detail` absent (`NULL`), not `""`. `error_detail` uses the same ban list as a problem body: no stack, no SQL, no exception class, no raw exception message, no upstream body. Map the four `error_code` values to fixed sentences. A `text/plain` body is valid when the type starts with `text/plain`, which is the API rule. Do not require `version=0.0.4` unless the API says so.

## Checks that hold

Resource versus UI shape. `api.md` heading `HTTP API v1` has no screen path. `frontend.md` heading `Frontend` says the page is one consumer and does not define a resource, a field, a method, or a URI. `latest_samples` is a `Sample` array on the sensor, same schema as the history collection (`openapi.yaml` `getSensor`, AIP-121 as quoted in `platform/docs/research/aip-136.md`). Units and window labels (`1h`, `24h`, `7d`) stay in `frontend.md`. They are not response fields. `frontend.md` line "api.md does not exist" is stale. It does not make this API a screen API. Do not add a `parent` query to match that note. The parent is the path.

A consumer other than the web UI. Each OpenAPI operation names its request, success body, and error bodies: list, create, get, update, and delete hub; scrape; list and get sensor; list and get sample; list and get scrape. Create, update, delete, scrape, get sample, and the scrape reads are not used by the panel. No operation reads the fragment or the view-state windows. `snake_case` JSON is the contract (`api.md` heading `JSON`). The UI is not required to discover a field.

That holds only for `openapi.yaml`. It does not hold for `backend.md` heading `Read routes`. Those two GETs cannot create a hub, scrape, or read a sensor. See finding 1.

Declared, and not defects: no authentication while bound to loopback; no host allow-list; `{hub}` instead of a `name` variable; `name` in a create body rejected rather than ignored (AIP-133 says ignored; `api.md` Departures says rejected); last page omits `next_page_token`; `:scrape` returns the scrape, including `FAILED`, with `201`.

## Not checked

No OpenAPI parser, Spectral, or `designing-apis/scripts/check_openapi.py`. AIP-134, AIP-135, and `google/rpc/code.proto` were not re-fetched; the status table was not re-proved from the proto. `JavaHttpChannel` source was not read. Idempotency byte matching was not executed. DNS rebinding for a caller-chosen hostname is inside the declared "any such URL" rule and was not given a new allow-list.
