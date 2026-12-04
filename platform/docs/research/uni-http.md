# Uni HTTP research

Facts below are copied from the Uni book and module reference fetched on 2026-12-02. Each API sits under the heading it came from. Nothing here was compiled or run.

Sources:

- [The Uni Book](https://wvlet.org/uni/book.md) via [llms-full.txt](https://wvlet.org/uni/llms-full.txt)
- [Installation](https://wvlet.org/uni/guide/installation.md)
- [Uni for AI Agents](https://wvlet.org/uni/guide/agents.md) (page title in the dump: "Uni for AI Agents")
- [Design](https://wvlet.org/uni/core/design.md)
- [HTTP Client](https://wvlet.org/uni/http/client.md)
- [REST Server](https://wvlet.org/uni/http/server.md) (`https://wvlet.org/uni/http/server` is a JS shell; the markdown page is the reference)
- [JSON](https://wvlet.org/uni/core/json.md)
- [Rx Basics](https://wvlet.org/uni/rx/basics.md) and [Rx Concurrency](https://wvlet.org/uni/rx/concurrency.md)
- [Cron](https://wvlet.org/uni/text/cron.md)
- [UniTest Quick Start](https://wvlet.org/uni/unitest/index.md)

## Version, Scala, JDK

**Uni for AI Agents → How do I add Uni to a build?** `2026.4.3` is the newest release. The same string is the dependency in book **1.1 Installation → Adding Uni to a project** and in **REST Server → Quick Start**.

**1.1 Installation → Prerequisites** and **Installation → Requirements**:

| Piece | Floor |
| --- | --- |
| Scala | 3.9 or newer. Book example and UniTest setup use `scalaVersion := "3.9.0"`. Older compilers cannot read the TASTy. |
| JDK | 25. "Uni targets the latest LTS release or above." **Design Principles → Latest LTS JDK** names JDK 25. **Uni for AI Agents → When should I use Uni?** says set up new projects with JDK 25 or later. |
| sbt | 1.9+ or sbt 2.x |

Other JDK numbers in the same docs, not the project floor:

- **REST Server → Cross-Platform Servers**: the built-in JVM server needs JDK 24+. `uni-netty` is the path "or an older JDK".
- **Rx Concurrency → RxScheduler → Platform Behavior**: default scheduler is a work-stealing pool. Blocking scheduler is "a virtual thread per task on JDK 24+; cached thread pool on JDK 17–23".
- **HTTP Client → Platform Backends**: JVM sync transport is `java.net.http.HttpClient` (Java 11+). That line describes the JDK API, not Uni's stated floor.

## Maven Central vs repo.wvlet.org

**Installation → The wvlet Maven Repository** and **Uni for AI Agents → How do I add Uni to a build?**:

- Every release, including `2026.4.3`, is on `https://repo.wvlet.org/maven2`. Site versions are the newest ones there.
- Only some releases are copied to Maven Central. Newest on Central: `2026.1.41`.
- Central-only builds pin `2026.1.41` or older and drop the wvlet resolver. Features after that, "such as Parquet support, are not on Central yet."
- A library published to Maven Central must depend on a Central Uni version and must not add the wvlet resolver.

This note did not query Maven Central or `repo.wvlet.org`. The split is what those two pages say.

### Mill repository line

**Installation → The wvlet Maven Repository**, comment `// Mill (build.mill)`:

```scala
def repositories = super.repositories() ++ Seq("https://repo.wvlet.org/maven2")
```

Same section, sbt:

```scala
resolvers += "wvlet" at "https://repo.wvlet.org/maven2"
```

## Design.bindSingleton

**3. Wiring with Design → A first wiring.** `bindSingleton[A]` means: when something needs `A`, build one and share it. `Design` is immutable. `build` constructs the graph, then tears it down when the block returns.

```scala
import wvlet.uni.design.Design

val design = Design.newDesign
  .bindSingleton[Database]
  .bindSingleton[UserService]

design.build[UserService] { users =>
  println(users.listUsers())
}
```

**3. Wiring with Design → The four ways to bind**:

| Binding | Use it when |
| --- | --- |
| `bindSingleton[A]` | `A` is a class Design can construct; you want one shared instance |
| `bindInstance[A](v)` | you already hold the value (config, a pre-built client) |
| `bindImpl[A, B]` | `A` is an interface and `B` is the implementation to use |
| `bindProvider[D, A](d => a)` | building `A` needs other bound values |

**Design → Binding Summary** adds `bindEagerSingleton[A]` ("Bind A as an eagerly-initialized singleton") and says `bindSingleton[A]` is "Bind A as a lazily-initialized singleton". **Design → Lifecycle Hooks** shows `.onInit`, `.onStart`, `.onShutdown` chained after `bindSingleton`. **Design → AutoCloseable Support**: a class that extends `AutoCloseable` is closed when the session ends.

A pre-built HTTP client is `bindInstance`, not `bindSingleton`. See HttpSyncClient below.

## Http.server and @Endpoint

**9. HTTP Clients and Servers → Routing without a switch statement** and **REST Server → Quick Start** / **Defining Endpoints**. `Http.server` is in the `uni` module. On the JVM it uses Netty when `uni-netty` is on the classpath, otherwise the built-in server (JDK 24+).

```scala
import wvlet.uni.http.HttpMethod
import wvlet.uni.http.router.{Endpoint, Router}
import wvlet.uni.http.Http
import wvlet.uni.http.router.RouterHandler

class UserController:
  @Endpoint(HttpMethod.GET, "/users/:id")
  def getUser(id: String): String = s"""{"id":"${id}"}"""

  @Endpoint(HttpMethod.GET, "/users")
  def listUsers(): Seq[String] = Seq("alice", "bob")

val router = Router.of[UserController]

Http
  .server
  .withPort(8080)
  .withRxHandler(RouterHandler(router))
  .start { _ => /* serve */ }
```

**REST Server → Defining Endpoints**: only `wvlet.uni.http.router.Endpoint` defines a route. Path parameter names must match method parameter names (`:id`). A returned `String` is `text/plain`. A returned `Seq[T]`, `Map`, or other type is JSON (**Response Conversion**). `start { server => ... }` stops the server when the block ends.

## HttpSyncClient

**2. A URL Fetcher → Step 2: Fetch the URL** names the type `wvlet.uni.http.HttpSyncClient`. **Step 3: Wire it with Design** builds it with `Http.client.newSyncClient` and closes it on session shutdown:

```scala
import wvlet.uni.http.{Http, HttpSyncClient, Request}

class UrlFetcher(client: HttpSyncClient):
  def fetch(url: String, showBody: Boolean): Unit =
    val response = client.send(Request.get(url))
    println(s"${response.status}  (${url})")
    if showBody then
      println(response.contentAsString.getOrElse(""))

val design = Design.newDesign
  .bindInstance[HttpSyncClient](Http.client.newSyncClient)
  .onShutdown(_.close())
  .bindSingleton[UrlFetcher]
```

**HTTP Client → Creating Clients → Sync Client**: `val client = Http.client.newSyncClient`. **Platform Backends**: JVM sync backend is `JavaHttpChannel` on `java.net.http.HttpClient`.

**HTTP Client → Making Requests → GET Request**: `client.send(Request.get(url))`. `response.status` is `HttpStatus`. `response.contentAsString` is the body. **POST Request**: `Request.post(url).withJsonContent("""{"name": "Alice"}""")`.

**HTTP Client → Client Configuration**:

```scala
val client = Http.client
  .withConnectTimeoutMillis(5000)
  .withReadTimeoutMillis(30000)
  .withMaxRetry(3)
  .newSyncClient
```

**HTTP Client → Error Handling**: `send` returns only 2xx. Most 4xx throw `HttpException`. Retryable statuses (5xx, 408, 429, and others) retry, then throw `HttpMaxRetryException` (not a subclass of `HttpException`). **Disabling Retry**: `Http.client.noRetry.newSyncClient` or `withMaxRetry(0)`. **Best Practices**: create the client once, call `close()` when done.

**9. HTTP Clients and Servers → The client, synchronous first**: start with the sync client. Async is `Http.client.newAsyncClient`, and `send` returns `Rx[HttpResponse]`.

## JSON encoding

Two tools. Do not mix them up.

**6. Data In, Data Out → When you don't own the shape** and **JSON → Parsing JSON**: `JSON.parse` (`import wvlet.uni.json.*`) builds a tree. Index objects with `(key)` and arrays with `(index)`. Leaves: `toStringValue`, `toLongValue`. **JSON → Converting to String**: `userJson.toJSON`. **JSON → Error Handling**: bad text throws `JSONParseException`.

**6. Data In, Data Out → When you own the shape**:

```scala
import wvlet.uni.weaver.Weaver

case class User(id: Long, name: String) derives Weaver

val json = Weaver.toJson(alice)        // {"id":123,"name":"Alice"}
val back = Weaver.fromJson[User](json) // User(123, Alice)
```

**HTTP Client → Example: REST Client** decodes a response with `Weaver.fromJson[User](response.contentAsString.getOrElse("{}"))` and encodes a body with `Request.post(url).withJsonContent(Weaver.toJson(user))`.

MessagePack on the same codec, same chapter: `Weaver.weave` / `Weaver.unweave`. Not used for HTTP JSON.

## UniTest

**4. Testing with UniTest → A first test** and **UniTest Quick Start**:

```scala
import wvlet.uni.test.UniTest

class CalculatorTest extends UniTest:
  test("adds two numbers") {
    val result = 2 + 3
    result shouldBe 5
  }
```

**Installation → Testing Framework** and **UniTest Quick Start → 1. Set up**:

```scala
libraryDependencies += "org.wvlet.uni" %% "uni-test" % "2026.4.3" % Test
testFrameworks += new TestFramework("wvlet.uni.test.Framework")
```

Quick Start uses `import wvlet.uni.test.*` so `shouldBe defined` and `shouldBe empty` resolve. **4. Testing with UniTest → Substitute, don't mock**: `addDesign(_ + appDesign + Design.newDesign.bindInstance[Database](FakeDatabase()))`. The test body can take the wired service as a parameter. Run with `sbt test`.

## Repeating scrape on the JVM

No page shows a scrape loop. These are the pieces that do exist.

**Cron** (`wvlet.uni.text.cron`) only parses and computes times. `Cron.parse("*/15 * * * *").next(instant)` returns the next `Instant`. It does not start a thread. Named zones are not built in: resolve `ZoneId` on the JVM and pass a `UtcOffset`.

**Rx Concurrency → RxScheduler → Periodic execution** is the scheduler:

```scala
import wvlet.uni.rx.RxScheduler

val default = RxScheduler.default
val blocking = RxScheduler.blocking

val periodic = default.scheduleAtFixedRate(
  initialDelay = 0,
  period = 5000,
  unit = java.util.concurrent.TimeUnit.MILLISECONDS
) {
  println("tick")
}

periodic.cancel
```

`blocking` is documented as the blocking I/O scheduler (virtual thread per task on JDK 24+). The periodic example is called on `default`, which on the JVM is a work-stealing pool. **Rx Concurrency → Best Practices** item 3: use `evalOnBlocking` for network calls. The docs do not show `scheduleAtFixedRate` on `blocking`, and they do not show `HttpSyncClient.send` inside the block. Do not put a blocking `send` on the default pool just because the tick example does.

**Rx Basics → Timers and Intervals → Periodic Interval** and **Caching → Periodic Refresh**:

```scala
val refreshing = Rx
  .interval(30, TimeUnit.SECONDS)
  .flatMap(_ => Rx.single(fetchLatestData()))
  .cache
```

`Rx.interval` emits the milliseconds since the previous tick. `flatMap` cancels the previous inner stream when a new tick arrives (**Rx Basics**, the sentence after the interval example). `fetchLatestData` in that snippet is not an HTTP call.

**Background Task** is one shot on a daemon thread. It is not a repeating schedule.

Practical shape, using only those APIs: one `HttpSyncClient` for the life of the process (**HTTP Client → Best Practices**: reuse, then `close()`), wired with `bindInstance(...).onShutdown(_.close())`. Drive the repeat with `scheduleAtFixedRate` or `Rx.interval`. Keep the blocking `send` off `RxScheduler.default`. Use `Cron.next` only when the period is a cron expression rather than a fixed delay. Retry policy is already on the sync client (`withMaxRetry` / `noRetry`); that is per request, not the schedule.
