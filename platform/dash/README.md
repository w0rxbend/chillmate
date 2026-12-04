# dash

Shared library for the two terminal dashboards. It holds one screen of hubs, sensors, and the latest gauges. `dashUni` and `dashGlyphora` both draw that screen. The HTTP read and the text layout live here so neither terminal toolkit depends on the other, and neither depends on the API module.

There is no `main`. Run [`../dashUni`](../dashUni/README.md) or [`../dashGlyphora`](../dashGlyphora/README.md).

## What a load does

`ApiClient.load` calls `GET /v1/hubs` and then `GET /v1/{hub}/sensors`. The page size is 100. A further page is not fetched. The screen says `more pages were not loaded`.

The client does not retry. Connect timeout is 5 seconds. Read timeout is 10 seconds. The default origin is `http://127.0.0.1:8080`.

The screen is one `DashView`: loading, no hubs, a `DashFailure`, or a ready list. `DashText` turns it into lines. It owns the sentence for each failure. `DashJson` decodes the API pages. A ready sensor shows the six `mijia_*` gauges when the JSON has them: temperature, humidity, battery, weight, rssi, and age.

## Check

From [`platform/`](../README.md):

```bash
./mill -j 1 dash.test
```
