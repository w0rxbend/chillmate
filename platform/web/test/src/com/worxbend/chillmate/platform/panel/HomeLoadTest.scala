package com.worxbend.chillmate.platform.panel

import PanelTestSupport.Now
import PanelTestSupport.flushMicrotasks
import PanelTestSupport.room
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.scalajs.concurrent.JSExecutionContext
import utest.*

object HomeLoadTest extends TestSuite:
  private given ExecutionContext = JSExecutionContext.queue

  private def hub(name: String): HubRow =
    HubRow(name, s"http://$name.local/metrics", "2026-12-04T12:00:00Z", "2026-12-04T12:00:00Z")

  private def sensor(hubName: String, id: String): SensorRow =
    SensorRow(s"$hubName/sensors/$id", id, "A4:C1:38:00:00:01", Seq.empty)

  val tests: Tests = Tests {
    test("roomsWith fans out across all hubs in parallel and sorts rooms by hub then id regardless of completion order") {
      val hubs = Vector(hub("hubs/west"), hub("hubs/east"), hub("hubs/north"))
      val westPromise = Promise[Either[LoadFailure, Vector[SensorRow]]]()
      val eastPromise = Promise[Either[LoadFailure, Vector[SensorRow]]]()
      val northPromise = Promise[Either[LoadFailure, Vector[SensorRow]]]()
      var startedHubs = Vector.empty[String]

      val loaded = HomeLoad.roomsWith(
        () => Future.successful(Right(hubs)),
        name => {
          startedHubs = startedHubs :+ name
          name match
            case "hubs/west"  => westPromise.future
            case "hubs/east"  => eastPromise.future
            case "hubs/north" => northPromise.future
            case _            => Future.successful(Right(Vector.empty))
        },
      )

      flushMicrotasks()
        .flatMap { _ =>
          // All hub sensor requests are started before any single hub resolves
          assert(startedHubs == Vector("hubs/west", "hubs/east", "hubs/north"))
          // Complete out of order
          northPromise.success(Right(Vector(sensor("hubs/north", "attic"))))
          westPromise.success(Right(Vector(sensor("hubs/west", "zeta"), sensor("hubs/west", "alpha"))))
          eastPromise.success(Right(Vector(sensor("hubs/east", "beta"))))
          loaded
        }
        .map { outcome =>
          assert(
            outcome.map(_.map(_.id)) == Right(
              Vector(
                RoomId("hubs/east/sensors/beta"),
                RoomId("hubs/north/sensors/attic"),
                RoomId("hubs/west/sensors/alpha"),
                RoomId("hubs/west/sensors/zeta"),
              )
            )
          )
        }
    }

    test("roomsWith short-circuits on hub failure and handles empty hubs without requesting sensors") {
      var sensorCalls = 0
      val onHubFailure = HomeLoad.roomsWith(
        () => Future.successful(Left(LoadFailure(Some(503)))),
        _ => {
          sensorCalls += 1
          Future.successful(Right(Vector.empty))
        },
      )
      val onEmptyHubs = HomeLoad.roomsWith(
        () => Future.successful(Right(Vector.empty)),
        _ => {
          sensorCalls += 1
          Future.successful(Right(Vector.empty))
        },
      )
      for
        failed <- onHubFailure
        empty <- onEmptyHubs
      yield
        assert(failed == Left(LoadFailure(Some(503))))
        assert(empty == Right(Vector.empty))
        assert(sensorCalls == 0)
    }

    test("roomsWith fails with the first failing hub outcome when partial hub loads fail") {
      val hubs = Vector(hub("hubs/east"), hub("hubs/north"), hub("hubs/west"))
      val outcome = HomeLoad.roomsWith(
        () => Future.successful(Right(hubs)),
        {
          case "hubs/east"  => Future.successful(Right(Vector(sensor("hubs/east", "hall"))))
          case "hubs/north" => Future.successful(Left(LoadFailure(Some(502))))
          case "hubs/west"  => Future.successful(Left(LoadFailure(Some(504))))
          case _            => Future.successful(Right(Vector.empty))
        },
      )
      outcome.map { result =>
        assert(result == Left(LoadFailure(Some(502))))
      }
    }

    test("historyWith passes exact query bounds, filters invalid samples, sorts points, and propagates failures") {
      val hall = room("hall")
      var capturedQuery = Option.empty[SampleQuery]
      val rows = Vector(
        SampleRow("s3", "mijia_temperature_celsius", 22.5, "2026-12-04T12:10:00Z", "c1"),
        SampleRow("sBadTime", "mijia_temperature_celsius", 99d, "not-a-timestamp", "c1"),
        SampleRow("sNaN", "mijia_temperature_celsius", Double.NaN, "2026-12-04T12:05:00Z", "c1"),
        SampleRow("s1", "mijia_temperature_celsius", 20.0, "2026-12-04T12:00:00Z", "c1"),
      )

      val okFuture = HomeLoad.historyWith(hall, Gauge.Temperature, Window.Week, Now) { query =>
        capturedQuery = Some(query)
        Future.successful(Right(rows))
      }
      val failFuture = HomeLoad.historyWith(hall, Gauge.Humidity, Window.Hour, Now) { _ =>
        Future.successful(Left(LoadFailure(Some(504))))
      }

      for
        ok <- okFuture
        failed <- failFuture
      yield
        val expectedBounds = PanelClock.bounds(Window.Week, Now)
        assert(capturedQuery == Some(SampleQuery(hall.hub, hall.id, Gauge.Temperature, expectedBounds)))
        assert(ok.map(_.map(_.value)) == Right(Vector(20.0, 22.5)))
        assert(failed == Left(LoadFailure(Some(504))))
    }

    test("onResult settles Right, Left, and NonFatal failed Futures") {
      var outcomes = Vector.empty[Either[LoadFailure, String]]
      HomeLoad.onResult[String](Future.successful(Right("ok")))(o => outcomes = outcomes :+ o)
      HomeLoad.onResult[String](Future.successful(Left(LoadFailure(Some(502)))))(o => outcomes = outcomes :+ o)
      HomeLoad.onResult[String](Future.failed[Either[LoadFailure, String]](new RuntimeException("boom")))(o =>
        outcomes = outcomes :+ o
      )

      flushMicrotasks().map { _ =>
        assert(
          outcomes == Vector(
            Right("ok"),
            Left(LoadFailure(Some(502))),
            Left(LoadFailure(None)),
          )
        )
      }
    }
  }
