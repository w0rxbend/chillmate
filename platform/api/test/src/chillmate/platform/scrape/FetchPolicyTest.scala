package chillmate.platform.scrape

import chillmate.platform.ApiFixture
import chillmate.platform.Loopback
import chillmate.platform.domain.ErrorCode
import chillmate.platform.domain.SequenceIds
import chillmate.platform.store.MemoryReadingStore

import java.util.concurrent.atomic.AtomicInteger
import wvlet.uni.control.Control
import wvlet.uni.http.ContentType
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON
import wvlet.uni.test.UniTest

class FetchPolicyTest extends UniTest:
  test("timeouts") {
    val client = HubMetricsScraper.syncClient()
    try
      val config = client.config
      assert(config.connectTimeoutMillis == 5000L)
      assert(config.readTimeoutMillis == 10000L)
      assert(config.retryContext.maxRetry == 0)
      assert(!config.followRedirects)
    finally client.close()
  }

  test("redirectIsUpstreamStatus") {
    val landed = new AtomicInteger(0)
    val port = new AtomicInteger(0)
    Control.withResource(ApiFixture.listen { request =>
      if request.path == "/landed" then
        landed.incrementAndGet()
        Response.ok.withTextContent(ApiFixture.LivingRoom).withContentType(ContentType.TextPlain)
      else
        Response(HttpStatus.Found_302).addHeader("Location", s"http://127.0.0.1:${port.get()}/landed")
    }) { upstream =>
      port.set(upstream.localPort)
      val metrics = s"http://127.0.0.1:${upstream.localPort}/metrics"
      withHub(metrics) { loop =>
        val saved = ApiFixture.json(loop.send(Request.post(loop.url("/v1/hubs/hall:scrape"))))
        assert(ApiFixture.stringField(saved, "state") == "FAILED")
        assert(ApiFixture.stringField(saved, "error_code") == ErrorCode.UpstreamStatus)
        assert(ApiFixture.stringField(saved, "state") != "SUCCEEDED")
        assert(landed.get() == 0)
      }
    }
  }

  test("stopsAtBodyCap") {
    val fat = "x" * (MetricsRead.MaxBodyBytes + 1)
    Control.withResource(ApiFixture.listen { _ =>
      Response.ok.withTextContent(fat).withContentType(ContentType.TextPlain)
    }) { upstream =>
      val metrics = s"http://127.0.0.1:${upstream.localPort}/metrics"
      withHub(metrics) { loop =>
        val saved = ApiFixture.json(loop.send(Request.post(loop.url("/v1/hubs/hall:scrape"))))
        assert(ApiFixture.stringField(saved, "state") == "FAILED")
        assert(ApiFixture.stringField(saved, "error_code") == ErrorCode.ExpositionInvalid)
        assert(ApiFixture.longField(saved, "sample_count") == 0L)
        val sensors = loop.send(Request.get(loop.url("/v1/hubs/hall/sensors")))
        assert(ApiFixture.arrayField(ApiFixture.json(sensors), "sensors").isEmpty)
      }
    }
  }

  test("textPlainPrefix") {
    Control.withResource(ApiFixture.listen { _ =>
      Response.ok.withTextContent(ApiFixture.LivingRoom).withContentType(ContentType.TextPlain)
    }) { plain =>
      Control.withResource(ApiFixture.listen { _ =>
        Response.ok.withTextContent(ApiFixture.LivingRoom).withContentType(ContentType.ApplicationOctetStream)
      }) { octet =>
        val plainUrl = s"http://127.0.0.1:${plain.localPort}/metrics"
        val octetUrl = s"http://127.0.0.1:${octet.localPort}/metrics"
        withHub(plainUrl) { loop =>
          val saved = ApiFixture.json(loop.send(Request.post(loop.url("/v1/hubs/hall:scrape"))))
          assert(ApiFixture.stringField(saved, "state") == "SUCCEEDED")
          assert(saved.get("error_code").isEmpty)
          val patched = loop.send(
            Request
              .patch(loop.url("/v1/hubs/hall?update_mask=metrics_url"))
              .withJsonContent(s"""{"metrics_url":"$octetUrl"}""")
          )
          assert(patched.statusCode == 200)
          Thread.sleep(1100)
          val rejected = ApiFixture.json(loop.send(Request.post(loop.url("/v1/hubs/hall:scrape"))))
          assert(ApiFixture.stringField(rejected, "state") == "FAILED")
          assert(ApiFixture.stringField(rejected, "error_code") == ErrorCode.ExpositionInvalid)
        }
      }
    }
  }

  private def withHub(metricsUrl: String)(check: Loopback => Unit): Unit =
    val ids = new SequenceIds
    val client = HubMetricsScraper.syncClient()
    val fetcher = new HubMetricsScraper(client)
    try
      Control.withResource(Loopback.open(new MemoryReadingStore(ids), fetcher, ApiFixture.clock, ids)) { loop =>
        val created = loop.send(
          Request
            .post(loop.url("/v1/hubs?hub_id=hall"))
            .withJsonContent(s"""{"metrics_url":"$metricsUrl"}""")
        )
        assert(created.statusCode == 201)
        check(loop)
      }
    finally fetcher.close()
