package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.Loopback

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import scala.util.Using
import wvlet.uni.control.Control
import wvlet.uni.http.ContentType
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.test.UniTest

class FetchPolicyTest extends UniTest:
  test("the metrics client has one deadline pair and does not follow or retry") {
    Control.withResource(MetricsRead.sync()) { client =>
      val config = client.config
      assert(config.connectTimeoutMillis == 5000L)
      assert(config.readTimeoutMillis == 10000L)
      assert(config.retryContext.maxRetry == 0)
      assert(!config.followRedirects)
    }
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
        val response = loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))
        assert(response.statusCode == 201)
        val saved = ApiFixture.json(response)
        assert(ApiFixture.stringField(saved, "state") == "FAILED")
        assert(ApiFixture.stringField(saved, "error_code") == "UPSTREAM_STATUS")
        assert(ApiFixture.longField(saved, "http_status") == 302L)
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
        val response = loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))
        assert(response.statusCode == 201)
        val saved = ApiFixture.json(response)
        assert(ApiFixture.stringField(saved, "state") == "FAILED")
        assert(ApiFixture.stringField(saved, "error_code") == "EXPOSITION_INVALID")
        assert(ApiFixture.longField(saved, "sample_count") == 0L)
        val sensors = loop.send(Request.get(loop.url("/v1/hubs/hall/sensors")))
        assert(sensors.statusCode == 200)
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
          val okScrape = loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))
          assert(okScrape.statusCode == 201)
          val saved = ApiFixture.json(okScrape)
          assert(ApiFixture.stringField(saved, "state") == "SUCCEEDED")
          assert(saved.get("error_code").isEmpty)
          val patched = loop.send(
            Request
              .patch(loop.url("/v1/hubs/hall?update_mask=metrics_url"))
              .withJsonContent(s"""{"metrics_url":"$octetUrl"}""")
          )
          assert(patched.statusCode == 200)
          val badScrape = loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))
          assert(badScrape.statusCode == 201)
          val rejected = ApiFixture.json(badScrape)
          assert(ApiFixture.stringField(rejected, "state") == "FAILED")
          assert(ApiFixture.stringField(rejected, "error_code") == "EXPOSITION_INVALID")
        }
      }
    }
  }

  test("refusedConnectionIsUpstreamUnavailable") {
    val closedPort = Using.resource(new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))(_.getLocalPort)
    val metrics = s"http://127.0.0.1:$closedPort/metrics"
    Control.withResource(MetricsRead.sync()) { client =>
      val gate = ApiFixture.openGate(new HubMetricsScraper(client).fetch)
      assert(gate.fetch("hall", metrics) == HubFetch.Unavailable)
    }
    withHub(metrics) { loop =>
      val response = loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))
      assert(response.statusCode == 201)
      val saved = ApiFixture.json(response)
      assert(ApiFixture.stringField(saved, "state") == "FAILED")
      assert(ApiFixture.stringField(saved, "error_code") == "UPSTREAM_UNAVAILABLE")
      assert(saved.get("http_status").isEmpty)
    }
  }

  test("upstreamErrorStatusesPreserveHttpStatus") {
    Seq(HttpStatus.NotFound_404 -> 404L, HttpStatus.ServiceUnavailable_503 -> 503L).foreach { (status, expected) =>
      Control.withResource(ApiFixture.listen(_ => Response(status))) { upstream =>
        val metrics = s"http://127.0.0.1:${upstream.localPort}/metrics"
        withHub(metrics) { loop =>
          val response = loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))
          assert(response.statusCode == 201)
          val saved = ApiFixture.json(response)
          assert(ApiFixture.stringField(saved, "state") == "FAILED")
          assert(ApiFixture.stringField(saved, "error_code") == "UPSTREAM_STATUS")
          assert(ApiFixture.longField(saved, "http_status") == expected)
        }
      }
    }
  }

  private def withHub(metricsUrl: String)(check: Loopback => Unit): Unit =
    Control.withResource(MetricsRead.sync()) { client =>
      Control.withResource(Loopback.open(new HubMetricsScraper(client))) { loop =>
        assert(ApiFixture.createHub(loop, "hall", metricsUrl).statusCode == 201)
        check(loop)
      }
    }
