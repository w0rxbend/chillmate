package chillmate.platform.http

import chillmate.platform.ApiFixture
import chillmate.platform.Loopback
import chillmate.platform.QuietFetcher
import chillmate.platform.ScriptedFetcher
import chillmate.platform.domain.SequenceIds
import chillmate.platform.scrape.FetchAttempt
import chillmate.platform.store.MemoryReadingStore

import wvlet.uni.control.Control
import wvlet.uni.http.Request
import wvlet.uni.test.UniTest

class RouteTest extends UniTest:
  test("methodNotAllowed") {
    Control.withResource(Loopback.open(new QuietFetcher())) { loop =>
      val response = loop.send(Request.post(loop.url("/v1/hubs/hall")))
      ApiFixture.expectProblem(
        response,
        405,
        "METHOD_NOT_ALLOWED",
        "method-not-allowed",
        "Method not allowed",
        "This method is not allowed on this path."
      )
      assert(response.header("Allow") == Some("GET, PATCH, DELETE"))
    }
  }

  test("scrapeColon") {
    val fetcher = new ScriptedFetcher(
      FetchAttempt.Loaded(404, "", Array.emptyByteArray),
      FetchAttempt.Loaded(404, "", Array.emptyByteArray)
    )
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    Control.withResource(Loopback.open(store, fetcher, ApiFixture.clock, ids)) { loop =>
      val created = loop.send(
        Request
          .post(loop.url("/v1/hubs?hub_id=hall"))
          .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
      )
      assert(created.statusCode == 201)
      val plain = loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))
      assert(plain.statusCode == 201)
      assert(plain.header("Location").exists(_.startsWith("/v1/hubs/hall/scrapes/")))
      Thread.sleep(1100)
      val encoded = loop.send(Request.post(loop.url("/v1/hubs/hall%3Ascrape")))
      assert(encoded.statusCode == 201)
      val missing = loop.send(Request.get(loop.url("/v1/gaugeSamples")))
      ApiFixture.expectProblem(
        missing,
        404,
        "NOT_FOUND",
        "not-found",
        "Not found",
        "The resource does not exist."
      )
    }
  }
