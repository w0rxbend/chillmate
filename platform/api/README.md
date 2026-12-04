# api

JVM service. It stores hubs and the samples scraped from each hub's Prometheus `/metrics`.

1. Apply [`../sql/schema.sql`](../sql/README.md) to a Timescale database.
2. Export `CHILLMATE_DB_PASSWORD`.
3. From [`platform/`](../README.md), run `./mill -j 1 api.run`.

`com.worxbend.chillmate.platform.Main` listens on `CHILLMATE_LISTEN_PORT`, default 8080. `PlatformServer.start` sets the port and does not set a host. There is no login.

A scrape is `POST /v1/hubs/{hub}:scrape` only. `HubScrapeLoop` is in the tree and is not started. `GET /uni/router.yaml` is 404. The wire contract is [`../docs/design/openapi.yaml`](../docs/design/openapi.yaml).

```bash
./mill -j 1 api.test
```
