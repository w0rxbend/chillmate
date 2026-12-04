# Uni frontend (separate Scala.js service)

A browser Scala.js app is a separate sbt project, bundled by Vite. It calls JSON over HTTP with the async client. It cannot use JDBC or `java.net.ServerSocket`. The book’s own UI is one HTML page that loads one module. It is not a component kit.

Read from `https://wvlet.org/uni/llms-full.txt` on 2026-12-02. Snippets below are copied from that text. They were not compiled in this repo.

## Sources

| Claim | Page |
| --- | --- |
| Separate Scala.js project, ES modules, Vite | [Chapter 13](https://wvlet.org/uni/book/ch13-00-vite.md) |
| npm facade (`@JSImport`) | [Chapter 12](https://wvlet.org/uni/book/ch12-00-npm-facades.md) |
| What is shared, and what a browser lacks | [Chapter 11](https://wvlet.org/uni/book/ch11-00-cross-platform.md) |
| `sbt-scalajs` 1.22.0, Uni `2026.4.3`, `%%` vs `%%%` | [1.1 Installation](https://wvlet.org/uni/book/ch01-01-installation.md), [Installation guide](https://wvlet.org/uni/guide/installation.md) |
| `withJsonContent`, async client in the browser | [Chapter 9](https://wvlet.org/uni/book/ch09-00-http.md) |
| `derives Weaver`, `toJson`, `fromJson` | [Chapter 6](https://wvlet.org/uni/book/ch06-00-data.md) |
| REST client that encodes and decodes JSON | [HTTP Client](https://wvlet.org/uni/http/client.md) |
| Socket server is not the Scala.js backend | [REST Server](https://wvlet.org/uni/http/server.md) |
| `Fiber` (the page that names JDBC) is not on Scala.js | [Fiber](https://wvlet.org/uni/control/fiber.md) |
| No `java.sql`, no `ServerSocket` in the 1.22.0 javalib | [scala-js `java/`](https://github.com/scala-js/scala-js/tree/v1.22.0/javalib/src/main/scala/java), [`java/net`](https://github.com/scala-js/scala-js/tree/v1.22.0/javalib/src/main/scala/java/net) |

Chapter 1 pins Uni `2026.4.3`, Scala `3.9.0`, JDK 25, sbt 1.9 or newer, and `sbt-scalajs` `1.22.0`. The installation guide says `2026.4.3` is on `https://repo.wvlet.org/maven2`. The newest copy on Maven Central named there is `2026.1.41`.

## Build: sbt plus Vite

Chapter 13 is a separate Scala.js project. It is not the `crossProject` from chapter 11. The linker must emit ES modules, or Vite cannot see `import { marked } from "marked"`.

`project/plugins.sbt` (plugin version from chapter 1):

```scala
addSbtPlugin("org.scala-js" % "sbt-scalajs" % "1.22.0")
```

`build.sbt` (chapter 13, plus the Uni line from chapters 1 and 11):

```scala
import org.scalajs.linker.interface.ModuleKind

lazy val app = project
  .enablePlugins(ScalaJSPlugin)
  .settings(
    scalaVersion := "3.9.0",
    scalaJSLinkerConfig ~= { _.withModuleKind(ModuleKind.ESModule) },
    libraryDependencies += "org.wvlet.uni" %% "uni" % "2026.4.3"
  )
```

On sbt 2.x, `%%` selects the Scala.js artifact. On sbt 1.x the installation guide uses `%%%` instead. The wvlet resolver, when Central does not have this version:

```scala
resolvers += "wvlet" at "https://repo.wvlet.org/maven2"
```

Chapter 13 then installs the bundler and the one npm package the facade names. The book pins no npm versions.

```bash
npm install marked
npm install --save-dev vite
```

`sbt app/fastLinkJS` writes ES modules under `target/scala-3.x/app-fastopt/`, entry `main.js`. `app/fullLinkJS` writes the optimized build under `app-opt/`. The book’s path uses the literal `scala-3.x`.

Two processes:

```bash
sbt "~app/fastLinkJS"
npx vite
```

Production is `sbt app/fullLinkJS`, then `npx vite build`, which writes `dist/`. The book’s `vite.config.js` is only `base: "./"`.

```javascript
import { defineConfig } from "vite"

export default defineConfig({
  base: "./",
})
```

### Mill

Uni does not show a Mill Scala.js module. The installation guide’s only Mill snippet adds the resolver:

```scala
// Mill (build.mill)
def repositories = super.repositories() ++ Seq("https://repo.wvlet.org/maven2")
```

The documented bundler for this service is Vite, in chapter 13. Do not treat a Mill `ScalaJSModule` from the Mill manual as a Uni recipe. That manual’s sample UI is scalatags, which this book does not use.

## HTTP JSON call

Chapter 9: `Request.post(url).withJsonContent("""{"name":"Alice"}""")` sets a JSON body. `response.contentAsString` is `Option[String]`. The same chapter says the client source is shared, but a browser has no synchronous HTTP, so browser code uses `newAsyncClient`.

The client reference names the backends. Scala.js sync is `NodeSyncHttpChannel` (Node.js only). Async is `FetchChannel` (browser and Node). In a browser, `newSyncClient` throws `NotImplementedError`.

Chapter 6: a case class you own uses `derives Weaver`. `Weaver.toJson` and `Weaver.fromJson` are the text codec. Derivation is compile-time, so the same codec is valid on Scala.js. The client reference’s REST example is the call shape. It uses the sync client; the browser swap is `newAsyncClient` and `Rx`, from chapter 9.

```scala
import wvlet.uni.http.{Http, Request}
import wvlet.uni.weaver.Weaver

case class User(id: Long, name: String) derives Weaver

val client = Http.client.newAsyncClient

client
  .send(
    Request
      .post("https://api.example.com/users")
      .withJsonContent(Weaver.toJson(User(1L, "Alice")))
  )
  .map { response =>
    Weaver.fromJson[User](response.contentAsString.getOrElse("{}"))
  }
```

`withAccept("application/json")` is a separate helper on the same `Request` builder. `send` returns only 2xx. Other statuses throw `HttpException` or, after retries, `HttpMaxRetryException`. Both can carry the response. That error split is in the client reference, not in chapter 9’s short example.

Chapter 10’s RPC client is a different wire format (MessagePack by default) and needs `sbt-uni` to generate the client. It is not the JSON call above. Chapter 9’s recap says the annotation router is JVM-only. The tip in that same chapter, and the REST server reference, say `@Endpoint` and `Router.of` also run on Node.js. This note follows the reference for the server, and does not use that router in the browser page.

## What Scala.js cannot do

JDBC and a server socket are JVM APIs. They are not in the Scala.js 1.22.0 javalib that matches the `sbt-scalajs` version in chapter 1.

| Missing piece | Evidence |
| --- | --- |
| JDBC (`java.sql`) | The 1.22.0 javalib packages under `java/` are `io`, `lang`, `math`, `net`, `nio`, `security`, and `util`. There is no `java.sql`. Uni’s Fiber page is the page that names JDBC, as a blocking call a fiber may make. That page says `Fiber` exists on the JVM and Scala Native only, because Scala.js has one thread and a blocking `join()` cannot wait. |
| `java.net.ServerSocket` | `java/net` in that javalib is `URI`, `URLDecoder`, `URLEncoder`, and `Throwables`. No `ServerSocket` and no `Socket`. |

Uni’s own server is not a workaround for `ServerSocket` in the browser. The REST server reference says `Http.server` is a built-in socket server on the JVM (JDK 24+) and on Scala Native. On Scala.js the backend is Node.js `http`. Chapter 11 says a browser has no synchronous HTTP and no filesystem, and that the sync HTTP client throws in the browser instead of pretending. A JVM-only library stays in `.jvm`, behind a shared interface, or that platform’s build fails.

## Smallest UI the book demonstrates

Chapter 13’s page is the whole surface:

```html
<body>
  <script type="module" src="/main.js"></script>
</body>
```

`main.js` imports `./style.css` (the book never shows that file) and then dynamically imports the Scala.js entry:

```javascript
import './style.css'
import('./target/scala-3.x/app-fastopt/main.js')
```

The Scala program in chapters 12 and 13 does not build a widget. It calls one facade method, `Marked.parse("# Hello")`, which the book says returns the string `"<h1>Hello</h1>"`. The book does not insert that string into the document. There is no component, no `RxElement`, and no CSS kit in chapters 11–13.

The Web UI reference (`RxElement`, uni-ui) is outside the book. This note does not adopt it.
