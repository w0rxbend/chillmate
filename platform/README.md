# platform

The readings store and the screens that call it. This tree is not the ESP32 board. The hub firmware is [`firmware/`](../firmware/README.md). The plastic case is [`cad/`](../cad/README.md).

1. Read [`board/README.md`](board/README.md) before treating that folder as hardware.
2. Start the API from [`api/README.md`](api/README.md).
3. Open one screen: [`web`](web/README.md), [`uniCli`](uniCli/README.md), or [`glyphora`](glyphora/README.md).

## Modules

| Folder | Mill module | What it is |
| --- | --- | --- |
| [`api/`](api/README.md) | `api` | JVM HTTP API. Scrapes a hub's `/metrics` and stores rows in Timescale. |
| [`web/`](web/README.md) | `web` | Scala.js Readings page. |
| [`board/`](board/README.md) | `board` | Shared dashboard library for the two terminals. No `main`. |
| [`uniCli/`](uniCli/README.md) | `uniCli` | Terminal dashboard on Uni CLI. Depends on `board`. |
| [`glyphora/`](glyphora/README.md) | `glyphora` | Terminal dashboard on glyphora. Depends on `board`. |
| [`sql/`](sql/README.md) |  | Timescale schema. The process does not apply it. |
| [`docs/`](docs/README.md) |  | Design notes for this service. The public site is [`../docs/`](../docs/). |

`web` does not depend on `api`. The two terminals do not depend on `api` either. They call HTTP.

Run every Mill command from this directory, one at a time. The launcher is `./mill`. Use `-j 1`.

```bash
./mill -j 1 api.test
./mill -j 1 web.fastLinkJS
./mill -j 1 board.test
./mill -j 1 uniCli.test
./mill -j 1 glyphora.test
```
