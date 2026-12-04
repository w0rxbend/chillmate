# Build

Run one command at a time. This survey did not run them. It did not start the server, Docker, a flash, Mill, or `chillmate-case validate`.

The case is a design proposal. It is not printed. Hardware dimensions are not measured.

## Firmware

From `firmware/`. The lines are the command table in `firmware/README.md`.

```sh
pio test -e native
pio run
pio run -t upload
pio device monitor
```

`pio test -e native` is the host tests. `pio run` builds. `pio run -t upload` flashes. `pio device monitor` is the serial log at 115200 baud. These were not run.

## CAD

From `cad/`, one at a time. `cad/README.md` says this PC resets under parallel load.

```sh
uv run --frozen chillmate-case preview
uv run --frozen chillmate-case validate
uv run --frozen chillmate-case parameters
uv run --frozen chillmate-case unmeasured
uv run --frozen chillmate-case export
```

`export` runs validation first. It writes `artifacts/reports/validation.json` even when a check fails. It writes no STEP file, no STL file, and no manifest in that case.

Development checks from the same README, still one at a time:

```sh
uv run --frozen ruff check .
uv run --frozen ruff format --check .
uv run --frozen mypy
uv run --frozen pytest
uv run --frozen chillmate-case validate
```

These were not run. `validate` was not re-run.

## Platform

From `platform/`. One module at a time. `./mill -j 1` keeps that run serial. These were not run.

```sh
./mill -j 1 api.test
./mill -j 1 web.test
./mill -j 1 dash.test
./mill -j 1 dashUni.test
./mill -j 1 dashGlyphora.test
```

`platform/docs/PLAN.md` prints `./mill api.test` and `./mill --no-daemon api.test` without `-j 1`. It also names `./mill web.fastLinkJS`. It does not print a server run command. Do not invent `./mill api.run`.

`./mill dashUni.run` and `./mill dashGlyphora.run` match those object names. They were not run. This page does not say what they print.

`platform/mill` is script version `1.4.1`. `platform/build.mill` sets mill-version `1.4.1` and mill-jvm-version `zulu:25`. Scala is `3.9.0` on `api`, `web`, `dash`, `dashUni`, and `dashGlyphora`. `api` depends on `org.wvlet.uni::uni:2026.4.3` and `org.postgresql:postgresql:42.7.15`.

`platform/web/main.js` imports `../out/web/fastLinkJS.dest/main.js`. `platform/web/vite.config.js` is only `base: "./"`. This page does not name an npm version or a Vite port.
