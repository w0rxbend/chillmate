package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.Loopback
import com.worxbend.chillmate.platform.ProblemShape
import com.worxbend.chillmate.platform.QuietFetcher
import com.worxbend.chillmate.platform.Reply
import com.worxbend.chillmate.platform.ScriptedFetcher

import wvlet.uni.control.Control
import wvlet.uni.http.Request
import wvlet.uni.test.UniTest

class RouteTest extends UniTest:
  private val NotFound =
    ProblemShape(404, "NOT_FOUND", "not-found", "Not found", "The resource does not exist.")

  test("methodNotAllowed") {
    Control.withResource(Loopback.open(new QuietFetcher())) { loop =>
      val response = loop.send(Request.post(loop.url("/v1/hubs/hall")))
      ApiFixture.expectProblem(
        response,
        ProblemShape(
          405,
          "METHOD_NOT_ALLOWED",
          "method-not-allowed",
          "Method not allowed",
          "This method is not allowed on this path.",
        ),
      )
      assert(response.header("Allow") == Some("GET, PATCH, DELETE"))
    }
  }

  test("a plain colon reaches the scrape route") {
    Control.withResource(Loopback.open(new ScriptedFetcher(Reply.status(404)))) { loop =>
      assert(createHall(loop) == 201)
      val plain = loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))
      assert(plain.statusCode == 201)
      assert(plain.header("Location").exists(_.startsWith("/v1/hubs/hall/scrapes/")))
    }
  }

  test("an encoded colon reaches the scrape route") {
    Control.withResource(Loopback.open(new ScriptedFetcher(Reply.status(404)))) { loop =>
      assert(createHall(loop) == 201)
      val encoded = loop.send(Request.post(loop.url("/v1/hubs/hall%3Ascrape")))
      assert(encoded.statusCode == 201)
    }
  }

  test("a path outside the contract is not found") {
    Control.withResource(Loopback.open(new QuietFetcher())) { loop =>
      ApiFixture.expectProblem(loop.send(Request.get(loop.url("/v1/gaugeSamples"))), NotFound)
    }
  }

  private def createHall(loop: Loopback): Int =
    loop
      .send(
        Request
          .post(loop.url("/v1/hubs?hub_id=hall"))
          .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
      )
      .statusCode
