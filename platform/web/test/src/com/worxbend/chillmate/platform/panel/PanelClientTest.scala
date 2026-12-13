package com.worxbend.chillmate.platform.panel

import java.io.IOException
import java.util.concurrent.TimeoutException
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext
import scala.scalajs.js
import utest.*
import wvlet.uni.control.Retry
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Response
import wvlet.uni.rx.Rx

object PanelClientTest extends TestSuite:
  private given ExecutionContext = JSExecutionContext.queue

  private final case class StubPage(rowsOnPage: Vector[Int], next_page_token: Option[String]) extends WirePage[Int]

  private val validHubPageJson: String =
    """{"hubs":[{"name":"hubs/hall","metrics_url":"http://127.0.0.1/metrics","create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z"}]}"""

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
        """{"hubs":[{"name":null,"metrics_url":"http://127.0.0.1/metrics","create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z"}]}""",
        """{"hubs":[{"name":"hubs/hall","metrics_url":null,"create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z"}]}""",
      )
      val badSensorDocs = Vector(
        "{}",
        """{"sensors":null}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m","latest_samples":null}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":null,"mac":"m","latest_samples":[]}]}""",
        """{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m","latest_samples":[{"name":"n","metric":null,"value":20,"observed_at":"2026-12-02T15:00:00Z","scrape":"c"}]}]}""",
      )
      val badSampleDocs = Vector(
        "{}",
        """{"samples":null}""",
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
  }
