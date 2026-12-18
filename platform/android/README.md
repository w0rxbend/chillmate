# android

Read-only Android app with the [`web`](../web/README.md) panel's rooms, for a phone. It is Scala 3 with Android Views and Canvas. There is no Kotlin, no Compose, and no Java beyond what the build generates.

- **Rooms.** One card per sensor across all hubs: temperature, humidity, battery, signal, when it was last heard, and a 24 h temperature sparkline. The dot turns amber after 5 minutes and red after 30. The header counts live sensors and averages them.
- **Sensor.** Rings for the four gauges, and a chart of one gauge over 1 h, 24 h, or 7 d with low, average, and high. Drag or hold on the chart to read a value. **Show as a table** lists the same points.
- **Server.** The dashboard address, saved on the phone. **Test** reads the hubs and sensors once.

The rooms reload every minute while on screen and when you tap refresh. Sparklines reload every 5 minutes, as on the web panel. A failed load says what to change. Rotation keeps the loaded data. After process death, the open sensor, gauge, window, and table come back and load again.

The app sends GET only, through the dashboard's `/v1` proxy: `/v1/hubs`, `/v1/hubs/{hub}/sensors`, and `.../samples`. Every list follows `next_page_token`, up to the web panel's limits. One request may take 30 s in all.

## Point it at your computer

Use the dashboard's port, `CHILLMATE_PANEL_PORT` in `platform/.env`. It is 5173 when unset. The examples use 5175, the app's default.

The API accepts only a loopback `Host`. The `/v1` proxy in [`web/vite.config.js`](../web/vite.config.js) sets `changeOrigin`, so it forwards every request as 127.0.0.1. Point the app at the dashboard's port, not the API's; the API's own port answers **The API refused this address**.

| Where the app runs | Address | What the computer needs |
| --- | --- | --- |
| Emulator, default address | `http://10.0.2.2:5175` | Nothing. |
| Emulator, or phone on USB | `http://127.0.0.1:5175` | `adb reverse tcp:5175 tcp:5175` |
| Phone on the same Wi-Fi | `http://<computer's numeric LAN IP>:5175` | `CHILLMATE_PANEL_HOST=0.0.0.0` then `docker compose up -d panel`, and the port open in the firewall, as in [Show it on a TV](../web/README.md#show-it-on-a-tv). Vite refuses host names such as `pc.local`. |

## Build, test, install

From [`platform/`](../README.md), one command at a time. The APKs need `ANDROID_HOME` with `platforms/android-37.0` and `build-tools/36.0.0`. `android.core.test` needs no SDK.

```bash
./mill -j 1 android.core.test            # JVM unit tests for core/
./mill -j 1 android.androidApk           # debug APK: out/android/androidApk.dest/app.apk
adb reverse tcp:5175 tcp:5175             # phone on USB only
adb install -r out/android/androidApk.dest/app.apk
adb shell am start -n com.worxbend.chillmate/com.worxbend.chillmate.platform.android.RoomsActivity
```

On the emulator the default address works as it is. On a phone on USB, open **Server**, enter `http://127.0.0.1:5175`, and tap **Save**.

## Release

`android.release` builds a non-debuggable APK, shrunk by R8, signed with your own key. Keep the key outside git. First put its password, on one line, in a file only you can read, such as `$HOME/keys/chillmate.pass`. The variables take absolute paths.

```bash
keytool -genkeypair -keystore "$HOME/keys/chillmate.jks" -storetype PKCS12 -alias chillmate \
  -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=chillmate" -storepass:file "$HOME/keys/chillmate.pass"
export CHILLMATE_ANDROID_KEYSTORE="$HOME/keys/chillmate.jks"
export CHILLMATE_ANDROID_KEY_ALIAS=chillmate
export CHILLMATE_ANDROID_KEY_PASSWORD_FILE="$HOME/keys/chillmate.pass"
./mill -j 1 android.release.androidApk   # out/android/release/androidApk.dest/app.apk
```

Raise `androidVersionCode` in [`package.mill`](package.mill) for every release. The two APKs share the application ID but not the key, so switching between them needs `adb uninstall com.worxbend.chillmate`, which also clears the saved address.

R8 runs in ProGuard-compatible mode with a rule that keeps Scala 3 lazy-val fields. With R8's defaults, or with the rule alone, the app crashes at launch with `NoSuchFieldException: ... $lzy1`. Mill keeps only the key's paths in `out/`, not the password. The release dex has about 4,100 method references; the debug dex has 61,094 of the 65,536 one dex holds.

## Build choices

- **Mill.** Mill 1.4.1 `AndroidAppScalaModule`, so the repo keeps one build tool. Mill runs aapt2, D8 or R8, and apksigner. It signs the debug APK with its own key in `~/.mill-android/`.
- **minSdk 33.** scala-library 3.9 compiles lazy vals to `VarHandle`, which Android has from API 33.
- **Target and compile SDK 37,** the installed platform.
- **`-release:17`** for scalac and javac, so D8 gets Java 17 class files. The `PlatformScala` flags, `-Werror` included, stay on.
- **No JSON library.** `core/Json.scala` is a small strict parser. uni would add about 14 MB of jars to the dex.
- **Cleartext** is allowed only in [`res/xml/network_security_config.xml`](res/xml/network_security_config.xml). Its base config allows every host, because a config cannot name a private IP range.
- **Local network.** Android 17 blocks LAN addresses, 10.0.2.2 included, until `ACCESS_LOCAL_NETWORK` is allowed. The app asks when a load needs it. Loopback addresses need no permission.

## Layout

| Path | What it holds |
| --- | --- |
| `core/` | Pure Scala: JSON, wire decoding, paging, URLs, the GET client, load threads, refresh, chart maths, colours, and all words. |
| `core/test/` | uni-test suites, run on the JVM. Local HTTP servers stand in for the API. |
| `src/` | Android code: `ChillmateApp`, `Feed` (threads and timers), three activities, and Canvas views. |
| `res/`, `AndroidManifest.xml` | Theme, colours, icon, network security config; permissions and activities. |

## Limits

- No instrumented or UI tests. The Android layer was checked by hand on an API 37 emulator.
- No offline cache. A cold start without the server shows a message, not old readings.
- The debug dex has about 4,400 method references of headroom. Past that D8 writes `classes2.dex`, which has not been tried.
- Over 40,320 samples in a day, a scrape faster than every 2 s, the 24 h views keep only the day's oldest part.
