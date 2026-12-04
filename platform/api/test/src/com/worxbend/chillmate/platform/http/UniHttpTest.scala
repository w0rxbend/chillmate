package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.Loopback
import com.worxbend.chillmate.platform.QuietFetcher

import wvlet.uni.control.Control
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.test.UniTest

class UniHttpTest extends UniTest:
  private def mediaType(response: Response): String =
    response.contentType.map(_.toString).getOrElse("")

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
