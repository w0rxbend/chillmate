# Frontend

The page is a quiet instrument panel for one room. It lists hubs, lists the sensors on the selected hub, shows the latest gauges for the selected sensor, and shows one gauge over a time window as a table. It is one consumer of the platform API. It does not define a resource, a field, a method, or a URI.

`platform/docs/design/api.md` does not exist. Until it names the methods, the four reads stay unbound. This note does not invent paths to fill that gap.

Checked against the research notes and the linked docs on 2026-12-02. Nothing here was compiled, linked, or opened in a browser.

## Sources

| Claim | Source |
| --- | --- |
| Separate browser bundle, one HTML page, Vite, ES modules | `platform/docs/research/uni-frontend.md`, [Chapter 13](https://wvlet.org/uni/book/ch13-00-vite.md) |
| Async browser client, `Weaver`, no sync HTTP in the browser | `platform/docs/research/uni-frontend.md`, `platform/docs/research/uni-http.md`, [HTTP Client](https://wvlet.org/uni/http/client.md) |
| Mill `ScalaJSModule`, `fastLinkJS` / `fullLinkJS`, `scalajs-dom` for the browser DOM | [Scala Web Project Examples](https://mill-build.org/mill/scalalib/web-examples.html) (Mill 1.4.1) |
| `moduleKind = ModuleKind.ESModule` | same page, WebAssembly example (`mill.scalajslib.api.ModuleKind`) |
| Mill resolver line only | [Installation](https://wvlet.org/uni/guide/installation.md), quoted in `platform/docs/research/uni-http.md` |
| Scala.js DOM calls used below (`document`, `createElement`, `textContent`, `appendChild`) | [Scala.js basic tutorial](https://www.scala-js.org/doc/tutorial/basic/index.html), `scalajs-dom` 2.8.1 |
| Resource `name`, opaque page tokens | `platform/docs/research/aip-136.md`, [AIP-122](https://google.aip.dev/122), [AIP-132](https://google.aip.dev/132), [AIP-158](https://google.aip.dev/158) |
| Gauge words and units | `platform/docs/research/firmware-metrics.md` |
| WCAG 2.2 AA criteria named below | [WCAG 2.2](https://www.w3.org/TR/WCAG22/) |
| Atkinson Hyperlegible, regular and bold, free for commercial use | [Braille Institute freefont](https://www.brailleinstitute.org/freefont/) |

Uni does not show a Mill Scala.js module. `platform/docs/research/uni-frontend.md` says not to treat a Mill `ScalaJSModule` as a Uni recipe, and not to copy that manual’s scalatags sample. This note uses Mill because the module is `platform/web`. It keeps the book’s page shape: one HTML document, one ES module, Vite, no component kit.

## Module

Directory: `platform/web`. It is its own Mill module, not a source root inside the API. The repo has no `build.mill` yet. This note does not add one. When the platform build root is `platform/`, this directory is the `web` module, the same layout as the Mill 1.4.1 `foo/package.mill.yaml` example.

Settings, not resolved against a real Mill run:

| Setting | Value | Why |
| --- | --- | --- |
| Module trait | `mill.scalajslib.ScalaJSModule` | Mill’s Scala.js example. Requires `scalaJSVersion`. |
| `scalaVersion` | `3.9.0` | Uni’s floor. Older compilers cannot read the TASTy (`platform/docs/research/uni-http.md`). Mill’s example uses 3.8.2. Do not copy that. |
| `scalaJSVersion` | `1.22.0` | Matches the Scala.js version whose javalib `platform/docs/research/uni-frontend.md` checked. Mill’s 1.4.1 example prints `1.20.2`. |
| `moduleKind` | `ModuleKind.ESModule` | Chapter 13: Vite must see ES module imports. The book sets this through sbt’s `scalaJSLinkerConfig` and `org.scalajs.linker.interface.ModuleKind`. Mill’s documented assignment is the wasm example’s `moduleKind` task. Do not turn on the WebAssembly backend. |
| Uni | `org.wvlet.uni` `uni` `2026.4.3` | Book version. Mill’s Scala.js operator on that page is `::`. The installation guide shows no Mill coordinate for this artifact. |
| DOM | `org.scala-js` `scalajs-dom` `2.8.1` | Current basic-tutorial version. Mill’s scalatags example still prints `2.2.0`. This module does not use scalatags. |

The build root adds the only Mill line Uni prints:

```scala
def repositories = super.repositories() ++ Seq("https://repo.wvlet.org/maven2")
```

`2026.4.3` is the release the installation guide puts on `https://repo.wvlet.org/maven2`. The same guide’s newest Central copy is `2026.1.41`. Central alone is the wrong pin for this module.

Unverified `package.mill.yaml` shape, using keys from the Mill 1.4.1 Scala.js example plus the versions above. `moduleKind` is not a key on that example’s yaml. Set it the way the wasm example sets the task.

```yaml
extends: mill.scalajslib.ScalaJSModule
scalaVersion: 3.9.0
scalaJSVersion: 1.22.0
mvnDeps:
- org.wvlet.uni::uni::2026.4.3
- org.scala-js::scalajs-dom::2.8.1
```

Link tasks are `fastLinkJS` (edit) and `fullLinkJS` (ship). The 1.4.1 page shows the output file as `main.js` under the task dest (`out/foo/fullLinkJS.dest/main.js`, `out/wasm/fastLinkJS.dest/main.js`). The page’s loader imports that file. It does not import the book’s sbt path `target/scala-3.x/app-fastopt/main.js`.

Vite is the bundler chapter 13 names. The book’s config is only `base: "./"`. Dev is `npx vite`. Production is `npx vite build`, which writes `dist/`. The book pins no npm version. The only npm package is Vite, as a dev dependency. No `marked`. No chart package.

JDK 25 is Uni’s build floor (`platform/docs/research/uni-http.md`). The browser does not run the JDK.

### Files

```text
platform/web/
  package.mill.yaml
  src/                 # Scala.js entry and the decode types
  test/src/            # one decode test, added with api.md
  index.html
  main.js              # imports ./style.css, then the linked main.js
  style.css
  vite.config.js
  fonts/               # Atkinson Hyperlegible regular and bold, plus its license
```

`main.js` follows chapter 13: import `./style.css`, then import the Scala.js entry. The book’s dynamic import path is replaced with the Mill dest above.

No shared JVM/JS module. There is no server module to share with. Decode types live in `platform/web` and copy field names from `api.md`. They are a client view, not the resource definition. A later shared module, on the JS variant only, can replace them. JVM-only libraries stay off this classpath. The page does not open a socket and does not use JDBC (`platform/docs/research/uni-frontend.md`).

### Client

Browser code uses `Http.client.newAsyncClient`. The backend is `FetchChannel`. `newSyncClient` throws `NotImplementedError` in the browser. Create the async client once for the page. The documented `close()` example is the sync client. This note does not call `close()` on the async client.

Reads are GET. The call is the chapter 9 client plus the documented `withAccept` helper. It was not compiled.

```scala
import wvlet.uni.http.{Http, Request}

val client = Http.client.newAsyncClient

client.send(Request.get(url).withAccept("application/json"))
```

`send` returns only 2xx, as `Rx`. Any other status throws `HttpException`, or `HttpMaxRetryException` after retries. Both can carry the response. That split is the client reference, not chapter 9’s short sample.

`response.contentAsString` is `Option[String]`. An empty option is the error state. Do not pass `"{}"` to `Weaver.fromJson`. That hides a missing body as an empty document. Decode with `Weaver.fromJson` only when the body is present. A decode failure is the same error state as a failed status. The JSON page documents `JSONParseException` for `JSON.parse`. It does not document that type for `Weaver.fromJson`. The page does not need `JSON.parse`.

The URL is whatever `api.md` specifies for that read. This module does not scrape the hub. `GET /metrics` on port 80 stays on the device (`platform/docs/research/firmware-metrics.md`). History is not on that port.

The page does not log response bodies or page tokens.

### Test

One Mill Scala.js test, run on Node the way `ScalaJSModule` runs tests. It decodes one list payload copied from `api.md` and fails if the resource `name` is dropped. No jsdom. No browser. The Mill 1.4.1 example’s test trait is `TestModule.Utest`. `uni-test` is documented for sbt, not for this Mill module. Do not write the fixture until `api.md` has a body to copy. A fixture invented here would become a second schema.

## Screens

One document. No router library. No marketing hero, no footer, no logo.

Sections mount only after the selection they need exists. A section that is not mounted is absent, not a blank card. Hub list is always mounted. Sensors mount after a hub is selected. Now and Samples mount after a sensor is selected.

The fragment stores view state, not a resource path. Keys are the selected resource `name` (AIP-122: `name` is the identity), the gauge id, and the window. Encode the `name`. Resource names contain `/`. A page token is not put in the fragment. AIP-158: the token is opaque, and it is not authorization. It stays in memory for the Next press.

Window values are `1h`, `24h`, and `7d`. Missing or unknown becomes `24h`. Those three are view state. The request’s time bounds are the parameters `api.md` defines. This note does not name them. If `api.md` has no time-bounded read, Samples cannot be built.

List calls omit `page_size` on the first page. AIP-158: omitting it is not an error, and the field must not be required. The Next control is shown only when the response includes the next-page field `api.md` names. The button sends that token back unchanged. An empty token means there is no Next control. The UI does not parse the token.

Child lists pass the selected parent’s `name` in the parent field `api.md` names (AIP-132). The UI does not choose the URI template.

```text
Readings

Hubs
  [ hub name          ]
  [ hub name          ]
  Next

Sensors
  [ sensor name       ]

Now
  23.4
  Temperature °C
  Humidity     46.7 %
  Battery        87 %
  Signal        -70 dBm
  Age         12 seconds

Samples
  ( ) 1 hour   (•) 24 hours   ( ) 7 days
  Temperature, 24 hours
  Time                          Value
  2026-12-02T00:00:00Z          23.4
```

Left aligned. The column is at most `40rem`. The page background is the panel color. Wider viewports add empty panel beside the column. They do not add a second column.

At 320, 768, 1024, and 1440 CSS pixels the stack is the same. At 320 the samples region scrolls horizontally inside itself (`overflow-x: auto` on the region, not on the document). The large figure may wrap.

### Hubs

`h2` “Hubs”. Each hub is a `button`. The visible title is the display string `api.md` defines. If `api.md` defines none, the title is the resource `name`. The selected button sets `aria-current="true"` ([`aria-current`](https://www.w3.org/TR/wai-aria-1.2/#aria-current)).

### Sensors

`h2` “Sensors”. Same button rule as hubs. The visible title follows `api.md`. This page does not require a MAC on the button. Firmware puts `mac` on the exposition (`platform/docs/research/firmware-metrics.md`). That label is not a field this page adds.

### Now

`h2` “Now”. One row per gauge the payload includes. A null or absent value is omitted, the same way the hub omits an unknown quantity. Omission is not an error.

Rows follow the payload order, except `mijia_temperature_celsius`. When that id is present it is the large figure and it is not repeated in the list. When it is absent, no row is enlarged. The id is the firmware family name. If `api.md` renames ids, this exception changes with `api.md`. No other id is special.

The large figure is text: the number, then the label and unit. Other rows are label, number, unit. Units are suffixes, not color.

| Gauge id | Label | Unit |
| --- | --- | --- |
| `mijia_temperature_celsius` | Temperature | °C |
| `mijia_humidity_percent` | Humidity | % |
| `mijia_battery_percent` | Battery | % |
| `mijia_weight_kilograms` | Weight | kg |
| `mijia_rssi_dbm` | Signal | dBm |
| `mijia_reading_age_seconds` | Age | seconds |

An id not in that table prints the id and the number, with no invented unit. The number is the decoded JSON number. Do not apply the hub’s `%.1f` formatting. JSON numbers are not Prometheus text.

There is no stale cutoff. Age is a row when the payload has it. A threshold would be a policy `api.md` has not set.

### Samples

`h2` “Samples”. The metric choices are the gauges Now is showing. Default metric is `mijia_temperature_celsius` when present, otherwise the first gauge. If Now has no rows, Samples is the empty state “No readings.” and the window controls are not mounted.

The window is a `fieldset` of three native radios. Legend: “Window”. Labels: “1 hour”, “24 hours”, “7 days”. Default checked: “24 hours”. Changing the radio or the metric loads the table again.

The table has a `caption` of the metric label plus the window (“Temperature, 24 hours”), and `th scope="col"` for “Time” and “Value” (WCAG 1.3.1). Each row is one sample. Time is the timestamp string the API returns. Do not reformat it. Value is the decoded number. No chart, no canvas, no sparkline.

### States

Each mounted region has loading, empty, and error. The status line is the first text in the region, `role="status"`, `aria-live="polite"`. While loading, the region is `aria-busy="true"`. Initial HTML for Hubs already says “Loading hubs.” so the first paint is not blank. A `noscript` paragraph says “This page needs JavaScript.”

| Region | Loading | Empty | Error |
| --- | --- | --- | --- |
| Hubs | Loading hubs. | No hubs. | Hubs did not load. |
| Sensors | Loading sensors. | No sensors on this hub. | Sensors did not load. |
| Now | Loading readings. | No readings. | Readings did not load. |
| Samples | Loading samples. | No samples in this window. | Samples did not load. |

The error line is followed by a `button` labeled “Try again”. It repeats that region’s read. It does not clear the other regions. When the failed response is attached to `HttpException` or `HttpMaxRetryException`, the line includes the status. No stack trace. No apology. Empty does not offer a create action. This page has no writes.

No timer. Latest means the read at selection time. Reload, or Try again, to read again. Age, when present, is how the panel shows that a gauge is old.

### DOM

Build nodes with `org.scalajs.dom.document`, `createElement`, `textContent`, and `appendChild`, as the Scala.js basic tutorial does. Put sensor titles and gauge ids in `textContent`, not `innerHTML`. The hub copies label text in as-is and does not escape quotes (`platform/docs/research/firmware-metrics.md`). A title must not become markup.

Interactive controls are `button`, `a` only if it navigates, native radio, and the Next `button`. No click handler on a `div`.

## Tokens

Custom properties in `style.css`. Scala does not set colors. The face is anodized aluminum: cool gray, black-green ink, one oxide color for errors. Square corners. No shadow. No gradient.

The memorable piece is the temperature figure. Everything else stays at label size. Rejected for this brief: a cream page, a terracotta or acid accent, a card grid, a chart, all-caps labels, monospace labels, and a second type family. Atkinson Hyperlegible Mono is not used.

### Type

One family. Atkinson Hyperlegible, regular (400) and bold (700), from the Braille Institute freefont page. Ship the files under `platform/web/fonts/` with the license file. Do not load them from Google Fonts. The hub is a LAN device. `font-display: swap` so a slow font does not hide the text ([`font-display`](https://developer.mozilla.org/en-US/docs/Web/CSS/@font-face/font-display)). Fallback: `sans-serif`. No italic.

| Token | Value |
| --- | --- |
| `--font` | `"Atkinson Hyperlegible", sans-serif` |
| `--size-reading` | `2.5rem`, weight 700, line-height 1.15 |
| `--size-title` | `1.25rem`, weight 700, line-height 1.3 |
| `--size-body` | `1rem`, weight 400, line-height 1.5 |
| `--size-label` | `0.875rem`, weight 400, line-height 1.4 |

`h1` and `h2` both use `--size-title`. The large figure uses `--size-reading`, and it is the only text at that size. Rows, table cells, and status text use `--size-body`. Secondary text uses `--size-label`. Do not skip a heading level. Do not use a heading style on a gauge label. Do not enlarge the page title to compete with the figure.

Numbers and the time column use `font-variant-numeric: tabular-nums`. That is a CSS request, not a claim that the font file ships tabular figures.

### Color

| Token | Hex | Use |
| --- | --- | --- |
| `--panel` | `#D5D8D2` | Page background |
| `--ink` | `#161A17` | Text, focus ring, selected mark |
| `--quiet` | `#3A463F` | Secondary text and rules |
| `--fault` | `#6E2C24` | Error text only |

Computed against `--panel` with the WCAG relative-luminance formula, not measured on a display: `--ink` about 12:1, `--quiet` about 7:1, `--fault` about 7:1. Body text needs 4.5:1 (1.4.3). The reading size is large text. A lighter hairline was tried and fell under 3:1 against `--panel` (1.4.11). Rules use `--quiet` for that reason.

`--fault` is never the only signal. The error sentence is always there (1.4.1).

`:focus-visible` is a `2px` solid `--ink` outline with `2px` offset (2.4.7). The outline is not covered by a later region (2.4.11). Focus Appearance (2.4.13) is AAA and is not a target.

### Space

The step is `0.25rem`. Three tokens:

| Token | Value |
| --- | --- |
| `--space-tight` | `0.5rem` |
| `--space-stack` | `1rem` |
| `--space-section` | `2rem` |

Page padding is `--space-stack` below 768px and `--space-section` from 768px up. Stack gap is `--space-stack`. Gap inside a row is `--space-tight`. Gap between regions is `--space-section`. No other distances.

Buttons, radios, and their labels hit at least 24 by 24 CSS pixels (2.5.8).

## Accessibility

Target is WCAG 2.2 AA, the criteria cited above, plus 2.1.1 Keyboard and 4.1.2 Name, Role, Value. Every control is a native control with a visible name. The status line carries loading, empty, and error. The table’s headers are `th`. Color does not encode the selected hub or the selected window: `aria-current` and a checked radio do.

No motion. `prefers-reduced-motion` has nothing to disable. Do not add a load animation.

## Rejected

| Option | Why it lost |
| --- | --- |
| sbt project from chapter 13 | The module is Mill. Vite, ES modules, and the one-page shell stay. |
| Mill’s scalatags UI | The book does not use it. `platform/docs/research/uni-frontend.md` says not to adopt that sample. |
| Uni Web UI (`RxElement`, uni-ui) | Outside the book. Same research note. |
| A chart library | Chapters 11–13 name none. The window is a table. |
| Laminar or another widget kit | Not required for four regions. |
| Polling with `Rx.interval` | Not needed to show latest and one window. |
| Browser scrape of `/metrics` | Wrong client. No history on that port. |
| A create or edit control | This page does not write, and `api.md` is not here to name a method. |
| Login screen | No credential is defined. A 401 uses the error line. |

## Not checked

No Mill build exists. The yaml was not resolved. `org.wvlet.uni::uni::2026.4.3` was not fetched. Mill 1.4.1 was not shown running `scalaJSVersion` `1.22.0` or Scala `3.9.0` on JDK 25. `scalajs-dom` 2.8.1 was not checked for that pair.

Contrast was computed, not measured in a browser. The font license file was not opened. The freefont page says commercial use is free. WCAG was not run through a checker. `api.md` was not read because it is not in the tree. Decode and DOM snippets were not compiled.
