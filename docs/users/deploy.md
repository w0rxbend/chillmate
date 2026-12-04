# Deploy

Start Docker yourself. This repo does not start it. Apply `platform/sql/schema.sql` out of band. Then start `chillmate.platform.Main` with `CHILLMATE_DB_PASSWORD` set.

This pass did not start Docker, did not apply the schema, did not start the API, and did not run Mill. `127.0.0.1` below is a design note, not a socket this pass saw.

## Database

Compose file: `platform/compose.yaml`. One service, `timescale`. The image pin stays in that file. This page does not copy the digest.

The file sets `POSTGRES_USER`, `POSTGRES_PASSWORD`, and `POSTGRES_DB` to `chillmate`. The published port is `127.0.0.1:5432:5432`. There is no volume. The file does not mount `sql/schema.sql`. The file does not start the container. The operator starts Docker.

Schema file: `platform/sql/schema.sql`. `platform/docs/PLAN.md` says apply that file out of band. The process does not run DDL. Missing tables fail the call. They do not create themselves. This page does not give a `psql` command. This pass did not apply the schema.

Tables in that file: `hub`, `sensor`, `scrape`, `sample`, `idempotency_key`, and `page_cursor`. `scrape` and `sample` are hypertables. The file is the schema. It is not pasted here.

## API process

The entry is `chillmate.platform.Main` in `platform/api/src/chillmate/platform/Main.scala`.

`CHILLMATE_DB_PASSWORD` is required. Empty is rejected. There is no fallback. Set it to the database password.

Other env names and fallbacks in `Main.scala`:

| Name | Fallback |
| --- | --- |
| `CHILLMATE_DB_HOST` | `127.0.0.1` |
| `CHILLMATE_DB_PORT` | `5432` |
| `CHILLMATE_DB_NAME` | `chillmate` |
| `CHILLMATE_DB_USER` | `chillmate` |
| `CHILLMATE_LISTEN_PORT` | `8080` |

`CHILLMATE_LISTEN_PORT` is passed only to `Http.server.withPort`. `PlatformServer.start` does not call `withHost`. It does not check a credential. There is no auth under `platform/api/src`. The handler sets `Cache-Control` in `stamp`. It does not set an ETag. v1 has no ETag.

Design notes say the Uni default bind is `127.0.0.1`. Sources: `platform/docs/design/backend.md` and `platform/docs/PLAN.md`. Those notes cite the Uni REST server page. This pass did not read the Uni `2026.4.3` jar and did not see a socket. A later Uni release can change that default while `withHost` stays unset.

`platform/docs/design/api.md`, heading Access, says the loopback bind is the access boundary. A non-loopback listen removes that boundary. Every method is then open on that network, including hub deletion and the fetch inside `:scrape`.

`ApiDesign.design` binds `PlatformServer` and calls `start` on start. It does not bind `UniRouterSurface`, `UniDispatch`, or `HubScrapeLoop`.

`platform/docs/PLAN.md` prints `./mill api.test` and `./mill --no-daemon api.test` from `platform/`. It does not print a server run command. Do not guess `./mill api.run`. Start `Main` with the env names above. Those Mill lines were not run.

`platform/mill` script version is `1.4.1`. `platform/build.mill` says mill-version `1.4.1` and mill-jvm-version `zulu:25`.

## Create a hub, then scrape once

A scrape is `POST /v1/hubs/{hub}:scrape` only. There is no second scrape path. `httpPath` also treats `%3A` and `%3a` as a colon on that same path.

Create, from `createHub` in `PlatformServer.scala`:

1. `POST /v1/hubs` with required query `hub_id`.
2. Send a JSON object whose only field is `metrics_url`. Unknown fields are rejected. `metrics_url` is required.
3. `hub_id` must match `IdPattern.hub` in `platform/api/src/chillmate/platform/domain/Model.scala`: `^[a-z][a-z0-9-]{2,61}[a-z0-9]$`, length 4 to 63.

`metrics_url` must pass `MetricsUrl.accept`. The rejection text is `metrics_url must be an http URL with path /metrics and no userinfo.` Scheme is `http` only. Path is `/metrics`. No userinfo, query, or fragment. Host is a DNS name, an IPv4 address, or a bracketed IPv6 literal. Port, if set, is 1 through 65535.

Scrape, from `scrapeHub` and `scrapeBody`:

1. `POST /v1/hubs/{hub}:scrape` with no query. `{hub}` is the id segment.
2. Body bytes may be empty, or the body may be an empty JSON object.
3. Any field is rejected with `The scrape body must be an empty object.`
4. A non-empty body needs `Content-Type: application/json` or `application/json; charset=utf-8`.
5. A body larger than 4096 bytes is rejected.

Optional header on create and scrape: `Idempotency-Key`. Absent is allowed. If present it must match the lowercase UUID pattern in `IdPattern.idempotencyKey`. Source: `withIdempotency` in `PlatformServer.scala`. The detail for a bad key is `Idempotency-Key must be a lowercase UUID.`

## The timer scrape is not started

`HubScrapeLoop` is not started by `Main` or `ApiDesign`. The only `new HubScrapeLoop` calls are in `platform/api/test/src/chillmate/platform/scrape/HubControlsTest.scala`. The class comment says its period is a chosen default until a schedule resource exists. That resource does not exist. `platform/docs/design/api.md` says a timer that calls `:scrape` is outside v1. Do not add a schedule.

## `/uni` is not served

`UniRouterSurface` defines `GET /uni/router.yaml`. `ApiDesign` does not bind that surface. `matchPath` has no `/uni` route. `UniHttpTest` expects status `404` and `application/problem+json` for `GET /uni/router.yaml`. The live route is 404. Do not open that URL for the contract.

The contract page is `platform/docs/design/openapi.yaml`, named from `platform/docs/design/api.md`.
