package chillmate.platform.store

import chillmate.platform.ApiFixture
import chillmate.platform.Loopback
import chillmate.platform.ScriptedFetcher
import chillmate.platform.domain.ErrorCode
import chillmate.platform.domain.SequenceIds
import chillmate.platform.scrape.FetchAttempt

import wvlet.uni.control.Control
import wvlet.uni.http.Request
import wvlet.uni.json.JSON
import wvlet.uni.test.UniTest

class StoreTest extends UniTest:
  test("repeatedGaugeInsertsAnotherRow") {
    val fetcher = new ScriptedFetcher(
      FetchAttempt.Loaded(200, "text/plain", ApiFixture.bytes(ApiFixture.LivingRoom)),
      FetchAttempt.Loaded(200, "text/plain", ApiFixture.bytes(ApiFixture.LivingRoom))
    )
    withHall(fetcher) { loop =>
      assert(scrape(loop).statusCode == 201)
      pause()
      assert(scrape(loop).statusCode == 201)
      val body = ApiFixture.json(samples(loop))
      assert(ApiFixture.arrayField(body, "samples").length == 12)
    }
  }

  test("successLeavesErrorDetailNull") {
    val fetcher = new ScriptedFetcher(
      FetchAttempt.Loaded(200, "text/plain", ApiFixture.bytes(ApiFixture.LivingRoom))
    )
    withHall(fetcher) { loop =>
      val saved = ApiFixture.json(scrape(loop))
      assert(ApiFixture.stringField(saved, "state") == "SUCCEEDED")
      assert(saved.get("error_detail").isEmpty)
      assert(saved.get("error_code").isEmpty)
    }
  }

  test("errorDetailIsTheFixedSentence") {
    val conflict =
      "mijia_temperature_celsius{name=\"living-room\",mac=\"A4:C1:38:00:00:02\"} 1\n"
    val fetcher = new ScriptedFetcher(
      FetchAttempt.Unreachable,
      FetchAttempt.Unreachable,
      FetchAttempt.Loaded(302, "", Array.emptyByteArray),
      FetchAttempt.Loaded(200, "text/plain", ApiFixture.bytes("mijia_temperature_celsius{name=\"li\\\"x\",mac=\"AA\"} 1\n")),
      FetchAttempt.Loaded(200, "text/plain", ApiFixture.bytes(ApiFixture.TemperatureLine)),
      FetchAttempt.Loaded(200, "text/plain", ApiFixture.bytes(conflict))
    )
    withHall(fetcher) { loop =>
      scrape(loop)
      pause()
      scrape(loop)
      pause()
      scrape(loop)
      pause()
      scrape(loop)
      pause()
      scrape(loop)
      val rows = ApiFixture.arrayField(ApiFixture.json(scrapes(loop)), "scrapes")
      assert(sentence(rows, ErrorCode.UpstreamUnavailable) == "The hub could not be reached.")
      assert(sentence(rows, ErrorCode.UpstreamStatus) == "The hub returned an HTTP status other than 200.")
      assert(sentence(rows, ErrorCode.ExpositionInvalid) == "The metrics exposition was rejected.")
      assert(sentence(rows, ErrorCode.SensorConflict) == "A sensor id on this hub is already stored with a different MAC.")
    }
  }

  private def withHall(fetcher: ScriptedFetcher)(check: Loopback => Unit): Unit =
    val ids = new SequenceIds
    Control.withResource(Loopback.open(new MemoryReadingStore(ids), fetcher, ApiFixture.clock, ids)) { loop =>
      val created = loop.send(
        Request
          .post(loop.url("/v1/hubs?hub_id=hall"))
          .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
      )
      assert(created.statusCode == 201)
      check(loop)
    }

  private def scrape(loop: Loopback): wvlet.uni.http.Response =
    loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))

  private def samples(loop: Loopback): wvlet.uni.http.Response =
    loop.send(Request.get(loop.url("/v1/hubs/hall/sensors/living-room/samples")))

  private def pause(): Unit = Thread.sleep(1100)

  private def scrapes(loop: Loopback): wvlet.uni.http.Response =
    loop.send(Request.get(loop.url("/v1/hubs/hall/scrapes?page_size=20")))

  private def sentence(rows: Seq[JSON.JSONValue], code: String): String =
    val found = rows.collectFirst {
      case obj: JSON.JSONObject if obj.get("error_code").contains(JSON.JSONString(code)) =>
        ApiFixture.stringField(obj, "error_detail")
    }
    found.getOrElse(throw IllegalStateException(s"Missing $code."))
