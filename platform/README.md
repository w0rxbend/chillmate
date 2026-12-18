# platform

The readings store and the screens that call it. The hub firmware is [`firmware/`](../firmware/README.md). The plastic case is [`cad/`](../cad/README.md).

1. Start the API from [`api/README.md`](api/README.md).
2. Open one screen: [`web`](web/README.md), [`dashUni`](dashUni/README.md), [`dashGlyphora`](dashGlyphora/README.md), or the [`android`](android/README.md) app.

## Modules

| Folder | Mill module | What it is |
| --- | --- | --- |
| [`api/`](api/README.md) | `api` | JVM HTTP API. Scrapes a hub's `/metrics` and stores rows in Timescale. |
| [`web/`](web/README.md) | `web` | Scala.js Readings page. |
| [`dash/`](dash/README.md) | `dash` | Shared dashboard library for the two terminals. No `main`. |
| [`dashUni/`](dashUni/README.md) | `dashUni` | Terminal dashboard on Uni CLI. Depends on `dash`. |
| [`dashGlyphora/`](dashGlyphora/README.md) | `dashGlyphora` | Terminal dashboard on glyphora. Depends on `dash`. |
| [`android/`](android/README.md) | `android`, `android.core` | Read-only Android app in Scala 3. `android.core` holds its pure logic and JVM tests. |
| [`sql/`](sql/README.md) |  | Timescale schema. The process does not apply it. |
| [`docs/`](docs/README.md) |  | Design notes for this service. The public site is [`../docs/`](../docs/). |

`web` does not depend on `api`. The two terminals and `android` do not depend on `api` either. They call HTTP.

Scala packages start with `com.worxbend.chillmate.platform`. Every Scala module shares the `PlatformScala` trait in `build.mill`. It compiles with `-deprecation -feature -Wunused:all -Werror`, so a warning fails the build.

Run every Mill command from this directory, one at a time. The launcher is `./mill`. Use `-j 1`.

```bash
./mill -j 1 api.test
./mill -j 1 web.test
./mill -j 1 web.fastLinkJS
./mill -j 1 dash.test
./mill -j 1 dashUni.test
./mill -j 1 dashGlyphora.test
./mill -j 1 android.core.test
./mill -j 1 android.androidApk
```

`android.androidApk` needs `ANDROID_HOME` with `platforms/android-37.0` and `build-tools/36.0.0`, and so does `./mill __.compile`. `android.core.test` does not. The release APK is in [`android/README.md`](android/README.md#release).
