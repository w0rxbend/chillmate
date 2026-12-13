package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.Loopback
import com.worxbend.chillmate.platform.ProblemShape
import com.worxbend.chillmate.platform.QuietFetcher

import java.util.Locale
import wvlet.uni.control.Control
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.test.UniTest

class UniHttpTest extends UniTest:
  private def mediaType(response: Response): String =
    response.contentType.map(_.toString).getOrElse("")

  private def assertNoCorsHeaders(response: Response): Unit =
    val corsHeaders = response.headers.entries.filter { (key, _) =>
      key.toLowerCase(Locale.ROOT).startsWith("access-control-")
    }
    assert(corsHeaders.isEmpty)

  test("hubs list and paths outside the contract are not found") {
    Control.withResource(Loopback.open(new QuietFetcher())) { loop =>
      val hubs = loop.send(Request.get(loop.url("/v1/hubs")))
      assert(hubs.statusCode == 200)
      assert(mediaType(hubs).startsWith("application/json"))
      val router = loop.send(Request.get(loop.url("/uni/router.yaml")))
      assert(router.statusCode == 404)
      assert(mediaType(router).startsWith("application/problem+json"))
      assert(router.header("Cache-Control") == Some("no-store"))
      val missing = loop.send(Request.get(loop.url("/v1/nope")))
      assert(missing.statusCode == 404)
      assert(mediaType(missing).startsWith("application/problem+json"))
    }
  }

  test("cross-origin requests receive no CORS headers and OPTIONS returns 405 with Allow and no-store") {
    Control.withResource(Loopback.open(new QuietFetcher())) { loop =>
      val evilOrigin = "https://evil.example"

      val getResp = loop.send(Request.get(loop.url("/v1/hubs")).setHeader("Origin", evilOrigin))
      assert(getResp.statusCode == 200)
      assertNoCorsHeaders(getResp)

      val postResp = loop.send(
        ApiFixture
          .createHubRequest(s"http://127.0.0.1:${loop.port}", "hall")
          .setHeader("Origin", evilOrigin)
      )
      assert(postResp.statusCode == 201)
      assertNoCorsHeaders(postResp)

      val optionsResp = loop.send(
        Request
          .options(loop.url("/v1/hubs"))
          .setHeader("Origin", evilOrigin)
          .setHeader("Access-Control-Request-Method", "POST")
      )
      ApiFixture.assertProblem(
        optionsResp,
        ProblemShape(
          405,
          "METHOD_NOT_ALLOWED",
          "method-not-allowed",
          "Method not allowed",
          "This method is not allowed on this path.",
        ),
      )
      assert(optionsResp.header("Allow") == Some("GET, POST"))
      assert(optionsResp.header("Cache-Control") == Some("no-store"))
      assertNoCorsHeaders(optionsResp)
    }
  }

  test("live DELETE /v1/hubs/{hub} returns 204 with 0-byte body, no-store, and X-Request-Id") {
    Control.withResource(Loopback.open(new QuietFetcher())) { loop =>
      assert(ApiFixture.createHub(loop, "hall").statusCode == 201)
      val deleted = loop.send(Request.delete(loop.url("/v1/hubs/hall")))
      assert(deleted.statusCode == 204)
      assert(deleted.content.toContentBytes.isEmpty)
      assert(deleted.header("Cache-Control") == Some("no-store"))
      assert(deleted.header("X-Request-Id").exists(_.nonEmpty))
    }
  }
