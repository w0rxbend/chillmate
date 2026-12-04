# board

Shared library for the two terminal dashboards. It is not the ESP32 PCB, and it is not the case. Those are [`firmware/`](../../firmware/README.md) and [`cad/`](../../cad/README.md).

The name means the instrument panel: one screen of hubs, sensors, and the latest gauges. `uniCli` and `glyphora` both draw that screen. The HTTP read and the text layout live here so neither terminal toolkit depends on the other, and neither depends on the API module.

There is no `main`. Run [`../uniCli`](../uniCli/README.md) or [`../glyphora`](../glyphora/README.md).

## What a load does

`PlatformRead.load` calls `GET /v1/hubs` and then `GET /v1/{hub}/sensors`. The page size is 100. A further page is not fetched. The screen says `more pages were not loaded`.

The client does not retry. Connect timeout is 5 seconds. Read timeout is 10 seconds. The default origin is `http://127.0.0.1:8080`.

The screen is one of four states: loading, no hubs, a failure sentence, or a ready list. A ready sensor shows the six `mijia_*` gauges when the JSON has them: temperature, humidity, battery, weight, rssi, and age.

## Check

From [`platform/`](../README.md):

```bash
./mill -j 1 board.test
```
