package com.worxbend.chillmate.platform.panel

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext
import scala.scalajs.js
import utest.*
import wvlet.uni.control.Retry
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpMethod
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.rx.Rx

object PanelClientTest extends TestSuite:
  private given ExecutionContext = JSExecutionContext.queue

  private final case class StubPage(rowsOnPage: Vector[Int], next_page_token: Option[String]) extends WirePage[Int]:
    def rowsField: String = "rows"
    def isValidWire: Boolean = false
    def isValidRowJson(rawRow: JSONObject): Boolean = false

  private final class CyclicRetryException(response: Response, ctx: Retry.RetryContext)
      extends HttpMaxRetryException(response, ctx, new RuntimeException("seed")):
    var cycleCause: Throwable = this
    override def getCause: Throwable = cycleCause

  private val validHubPageJson: String =
    """{"hubs":[{"name":"hubs/hall","metrics_url":"http://127.0.0.1/metrics","create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z"}]}"""

  private def failingBodyResponse(error: => Throwable): Response =
    val failingStream = new InputStream:
      override def read(): Int = throw error
    Response.ok.withContent(HttpContent.stream(failingStream, -1L))

  val tests: Tests = Tests {
    test("allWith follows distinct tokens until the last page") {
      val pages = Map(
        None -> StubPage(Vector(1, 2), Some("p2")),
        Some("p2") -> StubPage(Vector(3), None),
      )
      PanelClient.allWith[Int, StubPage](token => Future.successful(Right(pages(token)))).map { result =>
        assert(result == Right(Vector(1, 2, 3)))
      }
    }

    test("allWith stops when next_page_token is empty") {
      var calls = 0
      val fetch: Option[String] => Future[Either[LoadFailure, StubPage]] = _ =>
        calls += 1
        Future.successful(Right(StubPage(Vector(1), Some(""))))
      PanelClient.allWith[Int, StubPage](fetch).map { result =>
        assert(result == Right(Vector(1)))
        assert(calls == 1)
      }
    }

    test("allWith stops when a page has no rows even if it returns a next_page_token") {
      var calls = 0
      val fetch: Option[String] => Future[Either[LoadFailure, StubPage]] = {
        case None =>
          calls += 1
          Future.successful(Right(StubPage(Vector.empty, Some("next"))))
        case Some(_) =>
          calls += 1
          Future.successful(Right(StubPage(Vector(99), None)))
      }
      PanelClient.allWith[Int, StubPage](fetch).map { result =>
        assert(result == Right(Vector.empty))
        assert(calls == 1)
      }
    }

    test("allWith stops on repeated or cyclic page tokens") {
      var seenCalls = Vector.empty[Option[String]]
      val pages = Map(
        None -> StubPage(Vector(1), Some("t1")),
        Some("t1") -> StubPage(Vector(2), Some("t2")),
        Some("t2") -> StubPage(Vector(3), Some("t1")),
      )
      val fetch: Option[String] => Future[Either[LoadFailure, StubPage]] = token =>
        seenCalls = seenCalls :+ token
        Future.successful(Right(pages(token)))
      PanelClient.allWith[Int, StubPage](fetch).map { result =>
        assert(result == Right(Vector(1, 2, 3)))
        assert(seenCalls == Vector(None, Some("t1"), Some("t2")))
      }
    }

    test("allWith enforces MaxPages cap even with distinct tokens") {
      var calls = 0
      val fetch: Option[String] => Future[Either[LoadFailure, StubPage]] = _ =>
        calls += 1
        Future.successful(Right(StubPage(Vector(calls), Some(s"token-$calls"))))
      PanelClient.allWith[Int, StubPage](fetch, maxRows = 1000, maxPages = 3).map { result =>
        assert(result == Right(Vector(1, 2, 3)))
        assert(calls == 3)
      }
    }

    test("allWith enforces MaxRows cap") {
      var calls = 0
      val fetch: Option[String] => Future[Either[LoadFailure, StubPage]] = _ =>
        calls += 1
        Future.successful(Right(StubPage(Vector(1, 2), Some(s"token-$calls"))))
      PanelClient.allWith[Int, StubPage](fetch, maxRows = 3, maxPages = 100).map { result =>
        assert(result == Right(Vector(1, 2, 1, 2)))
        assert(calls == 2)
      }
    }

    test("allWith stops immediately on mid-stream page failure without fetching later pages") {
      var seenCalls = Vector.empty[Option[String]]
      val fetch: Option[String] => Future[Either[LoadFailure, StubPage]] = { token =>
        seenCalls = seenCalls :+ token
        token match
          case None       => Future.successful(Right(StubPage(Vector(1), Some("p2"))))
          case Some("p2") => Future.successful(Left(LoadFailure(Some(503))))
          case Some(_)    => Future.successful(Right(StubPage(Vector(3), None)))
      }
      PanelClient.allWith[Int, StubPage](fetch).map { result =>
        assert(result == Left(LoadFailure(Some(503))))
        assert(seenCalls == Vector(None, Some("p2")))
      }
    }

    test("allWith stops when row count exactly reaches maxRows") {
      var calls = 0
      val fetch: Option[String] => Future[Either[LoadFailure, StubPage]] = _ =>
        calls += 1
        Future.successful(Right(StubPage(Vector(1, 2), Some(s"token-$calls"))))
      PanelClient.allWith[Int, StubPage](fetch, maxRows = 4, maxPages = 100).map { result =>
        assert(result == Right(Vector(1, 2, 1, 2)))
        assert(calls == 2)
      }
    }

    test("getWith decodes a 200 JSON response") {
      PanelClient
        .getWith[HubPage](_ => Rx.single(Response.ok.withJsonContent(validHubPageJson)), "/v1/hubs")
        .map { result =>
          assert(result.map(_.hubs.map(_.name)) == Right(Seq("hubs/hall")))
        }
    }

    test("getWith rejects non-200 responses with their HTTP status even when body is valid JSON") {
      PanelClient
        .getWith[HubPage](
          _ => Rx.single(Response(HttpStatus.BadGateway_502).withJsonContent(validHubPageJson)),
          "/v1/hubs",
        )
        .map { result =>
          assert(result == Left(LoadFailure(Some(502))))
        }
    }

    test("getWith returns LoadFailure(None) on 200 with invalid JSON") {
      PanelClient
        .getWith[HubPage](_ => Rx.single(Response.ok.withJsonContent("{not json")), "/v1/hubs")
        .map { result =>
          assert(result == Left(LoadFailure(None)))
        }
    }

    test("getWith recovers NonFatal Rx errors with HTTP status") {
      val error = HttpException.serverError("upstream failed", HttpStatus.ServiceUnavailable_503)
      PanelClient
        .getWith[HubPage](_ => Rx.exception(error), "/v1/hubs")
        .map { result =>
          assert(result == Left(LoadFailure(Some(503))))
        }
    }

    test("getWith guards synchronous send throws") {
      PanelClient
        .getWith[HubPage](_ => throw new RuntimeException("network unavailable"), "/v1/hubs")
        .map { result =>
          assert(result == Left(LoadFailure(None)))
        }
    }

    test("getWith completes with LoadFailure(None) when Rx completes empty") {
      PanelClient
        .getWith[HubPage](_ => Rx.empty[Response], "/v1/hubs")
        .map { result =>
          assert(result == Left(LoadFailure(None)))
        }
    }

    test("getWith maps HttpMaxRetryException response status or None") {
      val ctx = Retry.withBackOff(maxRetry = 0)
      val withResp = new HttpMaxRetryException(Response.badGateway, ctx, new RuntimeException("gateway"))
      val withoutResp = new HttpMaxRetryException(null, ctx, new RuntimeException("network"))
      for
        r1 <- PanelClient.getWith[HubPage](_ => Rx.exception(withResp), "/v1/hubs")
        r2 <- PanelClient.getWith[HubPage](_ => Rx.exception(withoutResp), "/v1/hubs")
        r3 <- PanelClient.getWith[HubPage](_ => Rx.single(Response.ok), "/v1/hubs")
      yield
        assert(r1 == Left(LoadFailure(Some(502))))
        assert(r2 == Left(LoadFailure(None)))
        assert(r3 == Left(LoadFailure(None)))
    }

    test("getWith unwraps HttpMaxRetryException causes and filters non-positive statuses") {
      val ctx = Retry.withBackOff(maxRetry = 0)
      val jsFetchFailure = HttpMaxRetryException.fromCause(ctx, js.JavaScriptException("TypeError: Failed to fetch"))
      val ioFailure = HttpMaxRetryException.fromCause(ctx, new IOException("socket reset"))
      val wrappedHttp503 =
        HttpMaxRetryException.fromCause(ctx, HttpException.serverError("upstream", HttpStatus.ServiceUnavailable_503))
      val wrappedConnFailure =
        HttpMaxRetryException.fromCause(ctx, HttpException.connectionFailed("refused", new IOException("ECONNREFUSED")))
      val nestedJsFailure = new HttpMaxRetryException(Response.internalServerError, ctx, jsFetchFailure)
      val nestedHttp502 = new HttpMaxRetryException(
        Response.internalServerError,
        ctx,
        new HttpMaxRetryException(Response.badGateway, ctx, new RuntimeException("gateway")),
      )
      val zeroStatusHttp = HttpException("zero", HttpStatus.ofCode(0))
      val zeroStatusRetry = new HttpMaxRetryException(Response(HttpStatus.ofCode(0)), ctx, new RuntimeException("zero"))

      for
        rJs <- PanelClient.getWith[HubPage](_ => Rx.exception(jsFetchFailure), "/v1/hubs")
        rIo <- PanelClient.getWith[HubPage](_ => Rx.exception(ioFailure), "/v1/hubs")
        rHttp503 <- PanelClient.getWith[HubPage](_ => Rx.exception(wrappedHttp503), "/v1/hubs")
        rConn <- PanelClient.getWith[HubPage](_ => Rx.exception(wrappedConnFailure), "/v1/hubs")
        rNestedJs <- PanelClient.getWith[HubPage](_ => Rx.exception(nestedJsFailure), "/v1/hubs")
        rNested502 <- PanelClient.getWith[HubPage](_ => Rx.exception(nestedHttp502), "/v1/hubs")
        rZeroHttp <- PanelClient.getWith[HubPage](_ => Rx.exception(zeroStatusHttp), "/v1/hubs")
        rZeroRetry <- PanelClient.getWith[HubPage](_ => Rx.exception(zeroStatusRetry), "/v1/hubs")
      yield
        assert(rJs == Left(LoadFailure(None)))
        assert(rIo == Left(LoadFailure(None)))
        assert(rHttp503 == Left(LoadFailure(Some(503))))
        assert(rConn == Left(LoadFailure(None)))
        assert(rNestedJs == Left(LoadFailure(None)))
        assert(rNested502 == Left(LoadFailure(Some(502))))
        assert(rZeroHttp == Left(LoadFailure(None)))
        assert(rZeroRetry == Left(LoadFailure(None)))
    }

    test("WirePage is covariant in its row type") {
      val page: WirePage[AnyVal] = StubPage(Vector(1, 2), None)
      assert(page.rowsOnPage == Vector(1, 2))
    }

    test("getWith maps TimeoutException under HttpMaxRetryException and non-positive response statuses to LoadFailure(None)") {
      val ctx = Retry.withBackOff(maxRetry = 0)
      val timeoutCause = HttpMaxRetryException.fromCause(ctx, new TimeoutException("request timed out"))
      val timeoutWithResp =
        new HttpMaxRetryException(Response.internalServerError, ctx, new TimeoutException("timed out"))
      val nestedTimeout = new HttpMaxRetryException(Response.badGateway, ctx, timeoutCause)

      for
        rDirectTimeout <- PanelClient.getWith[HubPage](_ => Rx.exception(new TimeoutException("direct timeout")), "/v1/hubs")
        rTimeout <- PanelClient.getWith[HubPage](_ => Rx.exception(timeoutCause), "/v1/hubs")
        rTimeoutResp <- PanelClient.getWith[HubPage](_ => Rx.exception(timeoutWithResp), "/v1/hubs")
        rNestedTimeout <- PanelClient.getWith[HubPage](_ => Rx.exception(nestedTimeout), "/v1/hubs")
        rZeroStatus <- PanelClient.getWith[HubPage](_ => Rx.single(Response(HttpStatus.ofCode(0)).withJsonContent(validHubPageJson)), "/v1/hubs")
        rNegStatus <- PanelClient.getWith[HubPage](_ => Rx.single(Response(HttpStatus.ofCode(-1)).withJsonContent(validHubPageJson)), "/v1/hubs")
      yield
        assert(rDirectTimeout == Left(LoadFailure(None)))
        assert(rTimeout == Left(LoadFailure(None)))
        assert(rTimeoutResp == Left(LoadFailure(None)))
        assert(rNestedTimeout == Left(LoadFailure(None)))
        assert(rZeroStatus == Left(LoadFailure(None)))
        assert(rNegStatus == Left(LoadFailure(None)))
    }

    test("getWith accepts valid empty and populated openapi.yaml page documents with unknown fields") {
      val validSensorJson =
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":"hall","mac":"AA:BB","latest_samples":[""" +
          """{"name":"n1","metric":"mijia_battery_percent","value":87,"observed_at":"2026-12-02T15:00:00Z","scrape":"c1"},""" +
          """{"name":"n2","metric":"mijia_temperature_celsius","value":23.4,"observed_at":"2026-12-02T15:00:00Z","scrape":"c1"}""" +
          """]}],"extra_field":true}"""
      val validSampleJson =
        """{"samples":[{"name":"n1","metric":"mijia_temperature_celsius","value":21.5,"observed_at":"2026-12-02T15:00:00Z","scrape":"c1"}],"next_page_token":"tok-1"}"""

      for
        emptyHubs <- PanelClient.getWith[HubPage](_ => Rx.single(Response.ok.withJsonContent("""{"hubs":[]}""")), "/v1/hubs")
        nullTokenHubs <- PanelClient.getWith[HubPage](
          _ => Rx.single(Response.ok.withJsonContent("""{"hubs":[],"next_page_token":null}""")),
          "/v1/hubs",
        )
        extraFieldHubs <- PanelClient.getWith[HubPage](
          _ => Rx.single(Response.ok.withJsonContent("""{"hubs":[],"unknown_field":123}""")),
          "/v1/hubs",
        )
        emptySensors <- PanelClient.getWith[SensorPage](
          _ => Rx.single(Response.ok.withJsonContent("""{"sensors":[]}""")),
          "/v1/hubs/h/sensors",
        )
        sensors <- PanelClient.getWith[SensorPage](
          _ => Rx.single(Response.ok.withJsonContent(validSensorJson)),
          "/v1/hubs/h/sensors",
        )
        emptySamples <- PanelClient.getWith[SamplePage](
          _ => Rx.single(Response.ok.withJsonContent("""{"samples":[]}""")),
          "/v1/hubs/h/sensors/s/samples",
        )
        samples <- PanelClient.getWith[SamplePage](
          _ => Rx.single(Response.ok.withJsonContent(validSampleJson)),
          "/v1/hubs/h/sensors/s/samples",
        )
      yield
        assert(emptyHubs == Right(HubPage(Seq.empty, None)))
        assert(nullTokenHubs == Right(HubPage(Seq.empty, None)))
        assert(extraFieldHubs == Right(HubPage(Seq.empty, None)))
        assert(emptySensors == Right(SensorPage(Seq.empty, None)))
        assert(sensors.map(_.sensors.head.latest_samples.map(_.value)) == Right(Seq(87.0, 23.4)))
        assert(emptySamples == Right(SamplePage(Seq.empty, None)))
        assert(samples.map(p => (p.samples.length, p.next_page_token)) == Right((1, Some("tok-1"))))
    }

    test("getWith rejects malformed 200 wire documents and null collection or row fields with LoadFailure(None)") {
      val badHubDocs = Vector(
        "{}",
        "[]",
        "null",
        """{"hubs":null}""",
        """{"hubs":"oops"}""",
        """{"sensors":[]}""",
        """{"hubs":[null]}""",
        """{"hubs":[{}]}""",
        """{"hubs":[],"next_page_token":123}""",
        """{"hubs":[],"next_page_token":false}""",
        """{"hubs":[],"next_page_token":{}}""",
        """{"hubs":[{"name":"","metrics_url":"http://127.0.0.1/metrics","create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z"}]}""",
        """{"hubs":[{"name":123,"metrics_url":"http://127.0.0.1/metrics","create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z"}]}""",
        """{"hubs":[{"name":null,"metrics_url":"http://127.0.0.1/metrics","create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z"}]}""",
        """{"hubs":[{"name":"hubs/hall","metrics_url":null,"create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z"}]}""",
        """{"hubs":[{"name":"hubs/hall","metrics_url":true,"create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z"}]}""",
      )
      val badSensorDocs = Vector(
        "{}",
        """{"sensors":null}""",
        """{"sensors":[],"next_page_token":42}""",
        """{"sensors":[{"name":"","display_name":"s","mac":"m","latest_samples":[]}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m"}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m","latest_samples":null}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":null,"mac":"m","latest_samples":[]}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":123,"mac":"m","latest_samples":[]}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m","latest_samples":[{"name":"n","metric":null,"value":20,"observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m","latest_samples":[{"name":"n","metric":"mijia_temperature_celsius","observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m","latest_samples":[{"name":"n","metric":"mijia_temperature_celsius","value":null,"observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m","latest_samples":[{"name":"n","metric":"mijia_temperature_celsius","value":false,"observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m","latest_samples":[{"name":"n","metric":"mijia_temperature_celsius","value":"21.5","observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}]}""",
      )
      val badSampleDocs = Vector(
        "{}",
        """{"samples":null}""",
        """{"samples":[],"next_page_token":true}""",
        """{"samples":[{"name":"n","metric":"m","observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}""",
        """{"samples":[{"name":"n","metric":"m","value":null,"observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}""",
        """{"samples":[{"name":"n","metric":"m","value":false,"observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}""",
        """{"samples":[{"name":"n","metric":"m","value":"21.5","observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}""",
        """{"samples":[{"name":1,"metric":"m","value":20,"observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}""",
        """{"samples":[{"name":"n","metric":"m","value":20,"observed_at":null,"scrape":"c"}]}""",
        """{"samples":[{"name":"n","metric":"m","value":20,"observed_at":"2026-12-02T15:00:00Z","scrape":null}]}""",
      )

      for
        hubResults <- Future.sequence(
          badHubDocs.map(doc => PanelClient.getWith[HubPage](_ => Rx.single(Response.ok.withJsonContent(doc)), "/v1/hubs"))
        )
        sensorResults <- Future.sequence(
          badSensorDocs.map(doc =>
            PanelClient.getWith[SensorPage](_ => Rx.single(Response.ok.withJsonContent(doc)), "/v1/hubs/h/sensors")
          )
        )
        sampleResults <- Future.sequence(
          badSampleDocs.map(doc =>
            PanelClient.getWith[SamplePage](_ => Rx.single(Response.ok.withJsonContent(doc)), "/v1/hubs/h/sensors/s/samples")
          )
        )
      yield
        assert(hubResults.forall(_ == Left(LoadFailure(None))))
        assert(sensorResults.forall(_ == Left(LoadFailure(None))))
        assert(sampleResults.forall(_ == Left(LoadFailure(None))))
    }

    test("getWith sends GET to the requested URL with Accept application/json header") {
      var captured: Option[Request] = None
      val targetUrl = "/v1/hubs?page_size=100"
      PanelClient
        .getWith[HubPage](
          request =>
            captured = Some(request)
            Rx.single(Response.ok.withJsonContent(validHubPageJson)),
          targetUrl,
        )
        .map { result =>
          assert(result.isRight)
          assert(captured.map(_.method) == Some(HttpMethod.GET))
          assert(captured.map(_.uri) == Some(targetUrl))
          assert(captured.flatMap(_.header("Accept")) == Some("application/json"))
        }
    }

    test("getWith fails the Future when a fatal Error arrives via OnFailure") {
      val fatal = new LinkageError("fatal rx failure")
      PanelClient
        .getWith[HubPage](_ => Rx.exception(fatal), "/v1/hubs")
        .failed
        .map {
          case boxed: ExecutionException => assert(boxed.getCause eq fatal)
          case other                     => assert(other eq fatal)
        }
    }

    test("getWith terminates on self-referential and 2-node cyclic HttpMaxRetryException chains") {
      val ctx = Retry.withBackOff(maxRetry = 0)
      val selfWith502 = new CyclicRetryException(Response.badGateway, ctx)
      val selfWithoutResp = new CyclicRetryException(null, ctx)

      val cycleA = new CyclicRetryException(Response.internalServerError, ctx)
      val cycleB = new CyclicRetryException(Response.badGateway, ctx)
      cycleA.cycleCause = cycleB
      cycleB.cycleCause = cycleA

      val cycleNoRespA = new CyclicRetryException(null, ctx)
      val cycleNoRespB = new CyclicRetryException(null, ctx)
      cycleNoRespA.cycleCause = cycleNoRespB
      cycleNoRespB.cycleCause = cycleNoRespA

      val cycleFallbackA = new CyclicRetryException(Response.badGateway, ctx)
      val cycleFallbackB = new CyclicRetryException(null, ctx)
      cycleFallbackA.cycleCause = cycleFallbackB
      cycleFallbackB.cycleCause = cycleFallbackA

      for
        rSelf502 <- PanelClient.getWith[HubPage](_ => Rx.exception(selfWith502), "/v1/hubs")
        rSelfNone <- PanelClient.getWith[HubPage](_ => Rx.exception(selfWithoutResp), "/v1/hubs")
        rTwoNode502 <- PanelClient.getWith[HubPage](_ => Rx.exception(cycleA), "/v1/hubs")
        rTwoNodeNone <- PanelClient.getWith[HubPage](_ => Rx.exception(cycleNoRespA), "/v1/hubs")
        rTwoNodeFallback <- PanelClient.getWith[HubPage](_ => Rx.exception(cycleFallbackA), "/v1/hubs")
      yield
        assert(rSelf502 == Left(LoadFailure(Some(502))))
        assert(rSelfNone == Left(LoadFailure(None)))
        assert(rTwoNode502 == Left(LoadFailure(Some(502))))
        assert(rTwoNodeNone == Left(LoadFailure(None)))
        assert(rTwoNodeFallback == Left(LoadFailure(Some(502))))
    }

    test("getWith drops HTTP 200 and out-of-range status codes while preserving valid error bounds") {
      val ctx = Retry.withBackOff(maxRetry = 0)
      val http200 = HttpException("ok", HttpStatus.Ok_200)
      val http99 = HttpException("low", HttpStatus.ofCode(99))
      val http600 = HttpException("high", HttpStatus.ofCode(600))
      val retry200 = new HttpMaxRetryException(Response.ok, ctx, new RuntimeException("ok"))
      val retry99 = new HttpMaxRetryException(Response(HttpStatus.ofCode(99)), ctx, new RuntimeException("low"))
      val retry600 = new HttpMaxRetryException(Response(HttpStatus.ofCode(600)), ctx, new RuntimeException("high"))

      for
        rResp99 <- PanelClient.getWith[HubPage](
          _ => Rx.single(Response(HttpStatus.ofCode(99)).withJsonContent(validHubPageJson)),
          "/v1/hubs",
        )
        rResp600 <- PanelClient.getWith[HubPage](
          _ => Rx.single(Response(HttpStatus.ofCode(600)).withJsonContent(validHubPageJson)),
          "/v1/hubs",
        )
        rResp100 <- PanelClient.getWith[HubPage](
          _ => Rx.single(Response(HttpStatus.ofCode(100)).withJsonContent(validHubPageJson)),
          "/v1/hubs",
        )
        rResp599 <- PanelClient.getWith[HubPage](
          _ => Rx.single(Response(HttpStatus.ofCode(599)).withJsonContent(validHubPageJson)),
          "/v1/hubs",
        )
        rHttp200 <- PanelClient.getWith[HubPage](_ => Rx.exception(http200), "/v1/hubs")
        rHttp99 <- PanelClient.getWith[HubPage](_ => Rx.exception(http99), "/v1/hubs")
        rHttp600 <- PanelClient.getWith[HubPage](_ => Rx.exception(http600), "/v1/hubs")
        rRetry200 <- PanelClient.getWith[HubPage](_ => Rx.exception(retry200), "/v1/hubs")
        rRetry99 <- PanelClient.getWith[HubPage](_ => Rx.exception(retry99), "/v1/hubs")
        rRetry600 <- PanelClient.getWith[HubPage](_ => Rx.exception(retry600), "/v1/hubs")
      yield
        assert(rResp99 == Left(LoadFailure(None)))
        assert(rResp600 == Left(LoadFailure(None)))
        assert(rResp100 == Left(LoadFailure(Some(100))))
        assert(rResp599 == Left(LoadFailure(Some(599))))
        assert(rHttp200 == Left(LoadFailure(None)))
        assert(rHttp99 == Left(LoadFailure(None)))
        assert(rHttp600 == Left(LoadFailure(None)))
        assert(rRetry200 == Left(LoadFailure(None)))
        assert(rRetry99 == Left(LoadFailure(None)))
        assert(rRetry600 == Left(LoadFailure(None)))
    }

    test("getWith maps 2-hop wrapped transport causes under synthetic HTTP 500 to LoadFailure(None)") {
      val ctx = Retry.withBackOff(maxRetry = 0)
      val wrappedIo = HttpMaxRetryException.fromCause(ctx, new RuntimeException("wrap", new IOException("reset")))
      val wrappedJs = HttpMaxRetryException.fromCause(
        ctx,
        new RuntimeException("wrap", js.JavaScriptException("TypeError: Failed to fetch")),
      )
      val wrappedTimeout =
        HttpMaxRetryException.fromCause(ctx, new RuntimeException("wrap", new TimeoutException("timed out")))
      val wrappedRetryIo = HttpMaxRetryException.fromCause(
        ctx,
        Retry.MaxRetryException(ctx.nextRetry(new IOException("socket closed"))),
      )
      val connWithoutCause = HttpMaxRetryException.fromCause(ctx, HttpException.connectionFailed("refused"))

      for
        rIo <- PanelClient.getWith[HubPage](_ => Rx.exception(wrappedIo), "/v1/hubs")
        rJs <- PanelClient.getWith[HubPage](_ => Rx.exception(wrappedJs), "/v1/hubs")
        rTimeout <- PanelClient.getWith[HubPage](_ => Rx.exception(wrappedTimeout), "/v1/hubs")
        rRetryIo <- PanelClient.getWith[HubPage](_ => Rx.exception(wrappedRetryIo), "/v1/hubs")
        rConnNoCause <- PanelClient.getWith[HubPage](_ => Rx.exception(connWithoutCause), "/v1/hubs")
      yield
        assert(rIo == Left(LoadFailure(None)))
        assert(rJs == Left(LoadFailure(None)))
        assert(rTimeout == Left(LoadFailure(None)))
        assert(rRetryIo == Left(LoadFailure(None)))
        assert(rConnNoCause == Left(LoadFailure(None)))
    }

    test("getWith unwraps Retry.MaxRetryException, nested wrappers, and HttpException response or cause") {
      val ctx = Retry.withBackOff(maxRetry = 0)
      val upstream503 = HttpException.serverError("upstream", HttpStatus.ServiceUnavailable_503)
      val retryWith503 = Retry.MaxRetryException(ctx.nextRetry(upstream503))
      val retryUnderSynthetic500 = HttpMaxRetryException.fromCause(ctx, retryWith503)
      val wrappedUnderSynthetic500 =
        HttpMaxRetryException.fromCause(ctx, new RuntimeException("outer", upstream503))
      val httpWithResponseOnly = new HttpException("gateway", status = None, response = Some(Response.badGateway))
      val httpWith200AndResponse =
        new HttpException("ok status", status = Some(HttpStatus.Ok_200), response = Some(Response.badGateway))
      val httpWithNestedCause = new HttpException("wrapper", status = None, cause = upstream503)

      for
        rDirectRetry <- PanelClient.getWith[HubPage](_ => Rx.exception(retryWith503), "/v1/hubs")
        rRetryUnder500 <- PanelClient.getWith[HubPage](_ => Rx.exception(retryUnderSynthetic500), "/v1/hubs")
        rWrappedUnder500 <- PanelClient.getWith[HubPage](_ => Rx.exception(wrappedUnderSynthetic500), "/v1/hubs")
        rRespOnly <- PanelClient.getWith[HubPage](_ => Rx.exception(httpWithResponseOnly), "/v1/hubs")
        rOkWithResp <- PanelClient.getWith[HubPage](_ => Rx.exception(httpWith200AndResponse), "/v1/hubs")
        rNestedCause <- PanelClient.getWith[HubPage](_ => Rx.exception(httpWithNestedCause), "/v1/hubs")
      yield
        assert(rDirectRetry == Left(LoadFailure(Some(503))))
        assert(rRetryUnder500 == Left(LoadFailure(Some(503))))
        assert(rWrappedUnder500 == Left(LoadFailure(Some(503))))
        assert(rRespOnly == Left(LoadFailure(Some(502))))
        assert(rOkWithResp == Left(LoadFailure(Some(502))))
        assert(rNestedCause == Left(LoadFailure(Some(503))))
    }

    test("allWith propagates a failed Future from initial and subsequent page fetches") {
      val firstBoom = new IllegalStateException("first page failed")
      val secondBoom = new IllegalStateException("second page failed")

      val firstPageFailure = PanelClient
        .allWith[Int, StubPage](_ => Future.failed(firstBoom))
        .failed
      val secondPageFailure = PanelClient
        .allWith[Int, StubPage] {
          case None    => Future.successful(Right(StubPage(Vector(1), Some("p2"))))
          case Some(_) => Future.failed(secondBoom)
        }
        .failed

      for
        err1 <- firstPageFailure
        err2 <- secondPageFailure
      yield
        assert(err1 eq firstBoom)
        assert(err2 eq secondBoom)
    }

    test("getWith maps null OnNext responses to LoadFailure(None)") {
      PanelClient
        .getWith[HubPage](_ => Rx.single(null.asInstanceOf[Response]), "/v1/hubs")
        .map { result =>
          assert(result == Left(LoadFailure(None)))
        }
    }

    test("getWith recovers NonFatal exceptions thrown while reading response content inside OnNext") {
      val readFailure = failingBodyResponse(new IllegalStateException("body read failed"))
      val httpReadFailure =
        failingBodyResponse(HttpException.serverError("upstream truncated", HttpStatus.BadGateway_502))

      for
        rPlain <- PanelClient.getWith[HubPage](_ => Rx.single(readFailure), "/v1/hubs")
        rHttp <- PanelClient.getWith[HubPage](_ => Rx.single(httpReadFailure), "/v1/hubs")
      yield
        assert(rPlain == Left(LoadFailure(None)))
        assert(rHttp == Left(LoadFailure(Some(502))))
    }

    test("getWith preserves HTTP status when send throws HttpException synchronously") {
      PanelClient
        .getWith[HubPage](
          _ => throw HttpException.serverError("upstream unavailable", HttpStatus.ServiceUnavailable_503),
          "/v1/hubs",
        )
        .map { result =>
          assert(result == Left(LoadFailure(Some(503))))
        }
    }

    test("getWith decodes non-WirePage Weaver values and rejects JSON null") {
      val sampleJson =
        """{"name":"n1","metric":"mijia_temperature_celsius","value":21.5,"observed_at":"2026-12-02T15:00:00Z","scrape":"c1"}"""
      val expected = SampleRow("n1", "mijia_temperature_celsius", 21.5, "2026-12-02T15:00:00Z", "c1")

      for
        valid <- PanelClient.getWith[SampleRow](_ => Rx.single(Response.ok.withJsonContent(sampleJson)), "/v1/sample")
        nullBody <- PanelClient.getWith[SampleRow](_ => Rx.single(Response.ok.withJsonContent("null")), "/v1/sample")
      yield
        assert(valid == Right(expected))
        assert(nullBody == Left(LoadFailure(None)))
    }
  }
