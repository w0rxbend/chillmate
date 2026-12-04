package com.worxbend.chillmate.platform.store

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.Loopback
import com.worxbend.chillmate.platform.Reply
import com.worxbend.chillmate.platform.ScriptedFetcher
import com.worxbend.chillmate.platform.domain.ScrapeFailure

import wvlet.uni.control.Control
import wvlet.uni.http.Request
import wvlet.uni.json.JSON
import wvlet.uni.test.UniTest

class StoreTest extends UniTest:
  test("repeatedGaugeInsertsAnotherRow") {
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.LivingRoom), Reply.text(ApiFixture.LivingRoom))
    withHall(fetcher) { loop =>
      assert(scrape(loop).statusCode == 201)
      assert(scrape(loop).statusCode == 201)
      val body = ApiFixture.json(samples(loop))
      assert(ApiFixture.arrayField(body, "samples").length == 12)
    }
  }

  test("successLeavesErrorDetailNull") {
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.LivingRoom))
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
    val badLabel = "mijia_temperature_celsius{name=\"li\\\"x\",mac=\"AA\"} 1\n"
    val fetcher = new ScriptedFetcher(
      Reply.unreachable,
      Reply.unreachable,
      Reply.status(302),
      Reply.text(badLabel),
      Reply.text(ApiFixture.TemperatureLine),
      Reply.text(conflict),
    )
    withHall(fetcher) { loop =>
      scrape(loop)
      scrape(loop)
      scrape(loop)
      scrape(loop)
      scrape(loop)
      val rows = ApiFixture.arrayField(ApiFixture.json(scrapes(loop)), "scrapes")
      assert(sentence(rows, ScrapeFailure.UpstreamUnavailable.code) == "The hub could not be reached.")
      assert(sentence(rows, ScrapeFailure.UpstreamStatus.code) == "The hub returned an HTTP status other than 200.")
      assert(sentence(rows, ScrapeFailure.ExpositionInvalid.code) == "The metrics exposition was rejected.")
      val conflictSentence = "A sensor id on this hub is already stored with a different MAC."
      assert(sentence(rows, ScrapeFailure.SensorConflict.code) == conflictSentence)
    }
  }

  private def withHall(fetcher: ScriptedFetcher)(check: Loopback => Unit): Unit =
    Control.withResource(Loopback.open(fetcher)) { loop =>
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

  private def scrapes(loop: Loopback): wvlet.uni.http.Response =
    loop.send(Request.get(loop.url("/v1/hubs/hall/scrapes?page_size=20")))

  private def sentence(rows: Seq[JSON.JSONValue], code: String): String =
    val found = rows.collectFirst {
      case obj: JSON.JSONObject if obj.get("error_code").contains(JSON.JSONString(code)) =>
        ApiFixture.stringField(obj, "error_detail")
    }
    found.getOrElse(throw IllegalStateException(s"Missing $code."))
