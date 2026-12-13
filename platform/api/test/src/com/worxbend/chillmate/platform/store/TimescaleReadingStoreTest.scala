package com.worxbend.chillmate.platform.store

import com.worxbend.chillmate.platform.domain.DeletePolicy
import com.worxbend.chillmate.platform.domain.DeleteResult
import com.worxbend.chillmate.platform.domain.GaugeSample
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubInsertError
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdempotencyClaim
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.PageCursor
import com.worxbend.chillmate.platform.domain.RequestFingerprint
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleKey
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.SampleWindow
import com.worxbend.chillmate.platform.domain.ScrapeCommit
import com.worxbend.chillmate.platform.domain.ScrapeFailure
import com.worxbend.chillmate.platform.domain.ScrapeKey
import com.worxbend.chillmate.platform.domain.ScrapeOutcome
import com.worxbend.chillmate.platform.domain.ScrapeTimes
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SequenceIds

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.sql.Array as SqlArray
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.sql.DataSource
import scala.jdk.CollectionConverters.*
import wvlet.uni.control.Fiber
import wvlet.uni.control.FiberCancelledException
import wvlet.uni.test.UniTest

class TimescaleReadingStoreTest extends UniTest:
  private val Now = Instant.parse("2026-12-13T10:00:00Z")
  private val WaitSeconds = 5L
  private val Hall = HubId.trusted("hall")
  private val Key = "123e4567-e89b-12d3-a456-426614174001"
  private val Fingerprint =
    RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", "hash".getBytes(StandardCharsets.UTF_8))
  private val Request = IdempotencyRequest(Key, Fingerprint, Now)

  test("claimIdempotency inserts first and returns Proceed without loading when 1 row is inserted") {
    val driver = new ScriptedJdbc
    driver.onUpdate(SqlText.purgeKeys, () => 0)
    driver.onUpdate(SqlText.insertKey, () => 1)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    assert(store.claimIdempotency(Request) == IdempotencyClaim.Proceed)
    assert(driver.executedSql == Vector(SqlText.purgeKeys, SqlText.insertKey))
    assert(driver.commits.get == 1)
  }

  test("claimIdempotency loads stored key on conflict and returns InFlight, Replay, or Mismatch") {
    val replayBytes = """{"ok":true}""".getBytes(StandardCharsets.UTF_8)
    val cases = Vector(
      (storedKeyRow(Fingerprint, None, None, None), IdempotencyClaim.InFlight),
      (
        storedKeyRow(Fingerprint, Some(201), Some("application/json"), Some(replayBytes)),
        IdempotencyClaim.Replay(201, Some("application/json"), replayBytes),
      ),
      (
        storedKeyRow(Fingerprint.copy(rawQuery = "hub_id=other"), None, None, None),
        IdempotencyClaim.Mismatch,
      ),
    )
    cases.foreach { (row, expected) =>
      val driver = new ScriptedJdbc
      driver.onUpdate(SqlText.purgeKeys, () => 0)
      driver.onUpdate(SqlText.insertKey, () => 0)
      driver.onQuery(SqlText.findKey, () => Vector(row))
      val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

      (store.claimIdempotency(Request), expected) match
        case (IdempotencyClaim.Replay(s1, c1, b1), IdempotencyClaim.Replay(s2, c2, b2)) =>
          assert(s1 == s2 && c1 == c2 && java.util.Arrays.equals(b1, b2))
        case (actual, target) =>
          assert(actual == target)
      assert(driver.executedSql == Vector(SqlText.purgeKeys, SqlText.insertKey, SqlText.findKey))
    }
  }

  test("claimIdempotency retries once when conflicting key vanishes before loadKey") {
    val driver = new ScriptedJdbc
    val inserts = new AtomicInteger(0)
    driver.onUpdate(SqlText.purgeKeys, () => 0)
    driver.onUpdate(SqlText.insertKey, () => if inserts.getAndIncrement() == 0 then 0 else 1)
    driver.onQuery(SqlText.findKey, () => Vector.empty)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    assert(store.claimIdempotency(Request) == IdempotencyClaim.Proceed)
    assert(
      driver.executedSql == Vector(SqlText.purgeKeys, SqlText.insertKey, SqlText.findKey, SqlText.insertKey)
    )
  }

  test("claimIdempotency returns InFlight if the retry also sees conflict then missing row") {
    val driver = new ScriptedJdbc
    driver.onUpdate(SqlText.purgeKeys, () => 0)
    driver.onUpdate(SqlText.insertKey, () => 0)
    driver.onQuery(SqlText.findKey, () => Vector.empty)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    assert(store.claimIdempotency(Request) == IdempotencyClaim.InFlight)
    assert(
      driver.executedSql == Vector(
        SqlText.purgeKeys,
        SqlText.insertKey,
        SqlText.findKey,
        SqlText.insertKey,
        SqlText.findKey,
      )
    )
  }

  test("insertHub returns AlreadyExists cleanly on 0 affected rows without rolling back or completing key") {
    val driver = new ScriptedJdbc
    driver.onUpdate(SqlText.insertHub, () => 0)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)
    val hub = HubRecord(Hall, "http://127.0.0.1/metrics", Now, Now)
    val writer = Some((_: HubRecord) => IdempotencyWrite(Key, 201, Some("application/json"), Array.emptyByteArray))

    assert(store.insertHub(hub, writer) == Left(HubInsertError.AlreadyExists))
    assert(driver.executedSql == Vector(SqlText.insertHub))
    assert(driver.commits.get == 1)
    assert(driver.rollbacks.get == 0)
  }

  test("insertHub writes hub and completes idempotency key in one transaction when 1 row is inserted") {
    val driver = new ScriptedJdbc
    driver.onUpdate(SqlText.insertHub, () => 1)
    driver.onUpdate(SqlText.completeKey, () => 1)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)
    val hub = HubRecord(Hall, "http://127.0.0.1/metrics", Now, Now)
    val writer = Some((_: HubRecord) => IdempotencyWrite(Key, 201, Some("application/json"), Array.emptyByteArray))

    assert(store.insertHub(hub, writer) == Right(hub))
    assert(driver.executedSql == Vector(SqlText.insertHub, SqlText.completeKey))
    assert(driver.commits.get == 1)
  }

  test("deleteHub locks the parent hub row before checking children or deleting") {
    val blocked = new ScriptedJdbc
    blocked.onQuery(SqlText.lockHub, () => Vector(hubRow(Hall)))
    blocked.onQuery(SqlText.hasChildren, () => Vector(Map(1 -> Boolean.box(true))))
    val blockedStore = new TimescaleReadingStore(blocked.dataSource, new SequenceIds)

    assert(blockedStore.deleteHub(Hall, DeletePolicy.KeepChildren) == DeleteResult.Blocked)
    assert(blocked.executedSql == Vector(SqlText.lockHub, SqlText.hasChildren))

    val missing = new ScriptedJdbc
    missing.onQuery(SqlText.lockHub, () => Vector.empty)
    val missingStore = new TimescaleReadingStore(missing.dataSource, new SequenceIds)

    assert(missingStore.deleteHub(Hall, DeletePolicy.Cascade) == DeleteResult.Missing)
    assert(missing.executedSql == Vector(SqlText.lockHub))

    val deleted = new ScriptedJdbc
    deleted.onQuery(SqlText.lockHub, () => Vector(hubRow(Hall)))
    deleted.onQuery(SqlText.hasChildren, () => Vector(Map(1 -> Boolean.box(false))))
    deleted.onUpdate(SqlText.deleteHub, () => 1)
    val deletedStore = new TimescaleReadingStore(deleted.dataSource, new SequenceIds)

    assert(deletedStore.deleteHub(Hall, DeletePolicy.KeepChildren) == DeleteResult.Deleted)
    assert(deleted.executedSql == Vector(SqlText.lockHub, SqlText.hasChildren, SqlText.deleteHub))
  }

  test("commitScrape locks the parent hub row before reading sensors and writing rows") {
    val driver = new ScriptedJdbc
    driver.onQuery(SqlText.lockHub, () => Vector(hubRow(Hall)))
    driver.onQuery(SqlText.sensorsOfHub, () => Vector.empty)
    driver.onUpdate(SqlText.insertSensor, () => 1)
    driver.onUpdate(SqlText.insertSample, () => 1)
    driver.onUpdate(SqlText.insertScrape, () => 1)
    driver.onUpdate(SqlText.completeKey, () => 1)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)
    val commit = ScrapeCommit(
      Hall,
      ResourceId.trusted("00000000000000000001"),
      ScrapeTimes(Now, Now, Now),
      "http://127.0.0.1/metrics",
      Right(Vector(GaugeSample("living-room", "A4:C1:38:00:00:01", "temperature", 21.5))),
    )
    val writer = Some((_: com.worxbend.chillmate.platform.domain.ScrapeRecord) =>
      IdempotencyWrite(Key, 201, Some("application/json"), Array.emptyByteArray)
    )

    store.commitScrape(commit, writer)
    assert(
      driver.executedSql == Vector(
        SqlText.lockHub,
        SqlText.sensorsOfHub,
        SqlText.insertSensor,
        SqlText.insertSample,
        SqlText.insertScrape,
        SqlText.completeKey,
      )
    )
  }

  test("a pre-cancelled Fiber fails before acquiring a JDBC connection") {
    val driver = new ScriptedJdbc
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)
    val entered = new CountDownLatch(1)
    val proceed = new CountDownLatch(1)
    val done = new CountDownLatch(1)
    val thrown = new AtomicReference[Option[Throwable]](None)

    val fiber = Fiber {
      try
        entered.countDown()
        try proceed.await(WaitSeconds, TimeUnit.SECONDS)
        catch case _: InterruptedException => ()
        try store.findHub(Hall)
        catch case err: Throwable => thrown.set(Some(err))
      finally done.countDown()
    }
    assert(entered.await(WaitSeconds, TimeUnit.SECONDS))
    fiber.cancel()
    proceed.countDown()
    assert(done.await(WaitSeconds, TimeUnit.SECONDS))

    assert(thrown.get.exists(_.isInstanceOf[FiberCancelledException]))
    assert(driver.connectionsOpened.get == 0)
  }

  test("cancelling a Fiber during a query cancels the active statement without closing the connection cross-thread") {
    val driver = new ScriptedJdbc
    val inQuery = new CountDownLatch(1)
    val cancelled = new CountDownLatch(1)
    val done = new CountDownLatch(1)
    val workerThread = new AtomicReference[Thread]()
    val closeThread = new AtomicReference[Thread]()
    driver.onConnectionClose = () => closeThread.set(Thread.currentThread())
    driver.onStatementCancel = () => cancelled.countDown()
    driver.onQuery(
      SqlText.findHub,
      () =>
        inQuery.countDown()
        awaitUninterruptibly(cancelled)
        throw SQLException("canceling statement due to user request", "57014")
      ,
    )
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    val fiber = Fiber {
      try
        workerThread.set(Thread.currentThread())
        try store.findHub(Hall)
        catch case _: SQLException => None
      finally done.countDown()
    }
    assert(inQuery.await(WaitSeconds, TimeUnit.SECONDS))
    fiber.cancel()
    assert(done.await(WaitSeconds, TimeUnit.SECONDS))

    assert(driver.statementCancels.get == 1)
    assert(driver.connectionsClosed.get == 1)
    assert(closeThread.get eq workerThread.get)
  }

  test("cancelling a Fiber after a transaction completes does not cancel statements or re-close connections") {
    val driver = new ScriptedJdbc
    driver.onQuery(SqlText.findHub, () => Vector(hubRow(Hall)))
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)
    val finished = new CountDownLatch(1)
    val allowExit = new CountDownLatch(1)
    val done = new CountDownLatch(1)

    val fiber = Fiber {
      try
        assert(store.findHub(Hall).isDefined)
        finished.countDown()
        try allowExit.await(WaitSeconds, TimeUnit.SECONDS)
        catch case _: InterruptedException => ()
      finally done.countDown()
    }
    assert(finished.await(WaitSeconds, TimeUnit.SECONDS))
    fiber.cancel()
    allowExit.countDown()
    assert(done.await(WaitSeconds, TimeUnit.SECONDS))

    assert(driver.statementCancels.get == 0)
    assert(driver.connectionsClosed.get == 1)
  }

  test("selectAll preserves primary SQLException and attaches close and rollback failures as suppressed") {
    val primary = SQLException("query read failed")
    val rsClose = SQLException("result set close failed")
    val stmtClose = SQLException("statement close failed")
    val rollbackErr = SQLException("rollback failed")
    val connClose = SQLException("connection close failed")

    val driver = new ScriptedJdbc
    driver.failResultSetNext = Some(primary)
    driver.failResultSetClose = Some(rsClose)
    driver.failStatementClose = Some(stmtClose)
    driver.failRollback = Some(rollbackErr)
    driver.failConnectionClose = Some(connClose)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    val caught = intercept[SQLException](store.deleteHub(Hall, DeletePolicy.Cascade))
    assert(caught eq primary)
    assert(caught.getSuppressed.toVector == Vector(rsClose, stmtClose, rollbackErr, connClose))
  }

  test("single-statement reads skip write transactions and attach close failures as suppressed") {
    val okDriver = new ScriptedJdbc
    okDriver.onQuery(SqlText.findHub, () => Vector(hubRow(Hall)))
    val okStore = new TimescaleReadingStore(okDriver.dataSource, new SequenceIds)
    assert(okStore.findHub(Hall).map(_.id) == Some(Hall))
    assert(okDriver.commits.get == 0)
    assert(okDriver.rollbacks.get == 0)
    assert(okDriver.autoCommitChanges.get == 0)

    val primary = SQLException("read-only query failed")
    val rsClose = SQLException("result set close failed")
    val stmtClose = SQLException("statement close failed")
    val connClose = SQLException("connection close failed")

    val failDriver = new ScriptedJdbc
    failDriver.failResultSetNext = Some(primary)
    failDriver.failResultSetClose = Some(rsClose)
    failDriver.failStatementClose = Some(stmtClose)
    failDriver.failConnectionClose = Some(connClose)
    val failStore = new TimescaleReadingStore(failDriver.dataSource, new SequenceIds)

    val caught = intercept[SQLException](failStore.findHub(Hall))
    assert(caught eq primary)
    assert(caught.getSuppressed.toVector == Vector(rsClose, stmtClose, connClose))
    assert(failDriver.rollbacks.get == 0)
  }

  test("latestSamplesForHub skips DB on empty input and batches sensors in one read-only query") {
    val emptyDriver = new ScriptedJdbc
    val emptyStore = new TimescaleReadingStore(emptyDriver.dataSource, new SequenceIds)
    assert(emptyStore.latestSamplesForHub(Hall, Vector.empty) == Map.empty)
    assert(emptyDriver.connectionsOpened.get == 0)
    assert(emptyDriver.executedSql.isEmpty)

    val living = SensorId.trusted("living-room")
    val cellar = SensorId.trusted("cellar")
    val ts = OffsetDateTime.ofInstant(Now, ZoneOffset.UTC)
    val driver = new ScriptedJdbc
    driver.onQuery(
      SqlText.latestSamplesForHub,
      () =>
        Vector(
          Map(
            1 -> ts,
            2 -> "00000000000000000002",
            3 -> "mijia_humidity_percent",
            4 -> Double.box(50.0),
            5 -> "00000000000000000010",
            6 -> living.value,
          ),
          Map(
            1 -> ts,
            2 -> "00000000000000000001",
            3 -> "mijia_temperature_celsius",
            4 -> Double.box(21.5),
            5 -> "00000000000000000010",
            6 -> living.value,
          ),
        ),
    )
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    val batched = store.latestSamplesForHub(Hall, Vector(living, cellar, living))
    assert(driver.connectionsOpened.get == 1)
    assert(driver.commits.get == 0)
    assert(driver.executedSql == Vector(SqlText.latestSamplesForHub))
    assert(driver.arraysCreated.get == 1)
    assert(driver.arraysFreed.get == 1)
    assert(driver.lastArrayElements.get == Vector(living.value, cellar.value))
    assert(batched(living).map(_.metric) == Vector("mijia_temperature_celsius", "mijia_humidity_percent"))
    assert(batched(cellar).isEmpty)
  }

  test("update preserves primary SQLException and attaches close and rollback failures as suppressed") {
    val primary = SQLException("update failed")
    val stmtClose = SQLException("statement close failed")
    val rollbackErr = SQLException("rollback failed")
    val connClose = SQLException("connection close failed")

    val driver = new ScriptedJdbc
    driver.onUpdate(SqlText.abandonKey, () => throw primary)
    driver.failStatementClose = Some(stmtClose)
    driver.failRollback = Some(rollbackErr)
    driver.failConnectionClose = Some(connClose)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    val caught = intercept[SQLException](store.abandonIdempotency(Key))
    assert(caught eq primary)
    assert(caught.getSuppressed.toVector == Vector(stmtClose, rollbackErr, connClose))
  }

  test("commit failure rolls back and attaches rollback and close failures as suppressed") {
    val primary = SQLException("commit failed")
    val rollbackErr = SQLException("rollback failed")
    val connClose = SQLException("connection close failed")

    val driver = new ScriptedJdbc
    driver.onUpdate(SqlText.insertCursor, () => 1)
    driver.failCommit = Some(primary)
    driver.failRollback = Some(rollbackErr)
    driver.failConnectionClose = Some(connClose)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    val caught = intercept[SQLException](store.putCursor("tok", PageCursor("hubs", "hubs", "hall"), Now))
    assert(caught eq primary)
    assert(driver.rollbacks.get == 1)
    assert(caught.getSuppressed.toVector == Vector(rollbackErr, connClose))
  }

  test("readScrape decodes nullable columns via wasNull and rejects unknown or inconsistent states") {
    val ts = OffsetDateTime.ofInstant(Now, ZoneOffset.UTC)
    val scrapeId = ResourceId.trusted("00000000000000000042")

    val succeededDriver = new ScriptedJdbc
    succeededDriver.onQuery(
      SqlText.findScrape,
      () =>
        Vector(
          scrapeRow(scrapeId, "SUCCEEDED", Some(200), 1, 6, None, None, ts)
        ),
    )
    val succeeded = new TimescaleReadingStore(succeededDriver.dataSource, new SequenceIds).findScrape(Hall, scrapeId)
    assert(succeeded.map(_.outcome) == Some(ScrapeOutcome.Succeeded(1, 6)))

    val unavailableDriver = new ScriptedJdbc
    unavailableDriver.onQuery(
      SqlText.findScrape,
      () =>
        Vector(
          scrapeRow(
            scrapeId,
            "FAILED",
            None,
            0,
            0,
            Some("UPSTREAM_UNAVAILABLE"),
            Some("The hub could not be reached."),
            ts,
          )
        ),
    )
    val unavailable =
      new TimescaleReadingStore(unavailableDriver.dataSource, new SequenceIds).findScrape(Hall, scrapeId)
    assert(unavailable.map(_.outcome) == Some(ScrapeOutcome.Failed(ScrapeFailure.UpstreamUnavailable, None)))

    val badRows = Vector(
      scrapeRow(scrapeId, "PENDING", Some(200), 0, 0, None, None, ts),
      scrapeRow(scrapeId, "SUCCEEDED", None, 1, 1, None, None, ts),
      scrapeRow(scrapeId, "FAILED", Some(502), 0, 0, None, None, ts),
      scrapeRow(scrapeId, "FAILED", None, 0, 0, Some("UNKNOWN_ERROR"), None, ts),
    )
    badRows.foreach { row =>
      val badDriver = new ScriptedJdbc
      badDriver.onQuery(SqlText.findScrape, () => Vector(row))
      val store = new TimescaleReadingStore(badDriver.dataSource, new SequenceIds)
      val err = intercept[IllegalStateException](store.findScrape(Hall, scrapeId))
      assert(err.getMessage.contains("unknown state"))
    }
  }

  test("every TimescaleReadingStore SQL statement binds exact 1..N placeholder indices for both present and absent options") {
    val driver = new ScriptedJdbc
    val ts = OffsetDateTime.ofInstant(Now, ZoneOffset.UTC)
    val living = SensorId.trusted("living-room")
    val sampleId = ResourceId.trusted("00000000000000000001")
    val scrapeId = ResourceId.trusted("00000000000000000002")

    driver.onQuery(SqlText.findHub, () => Vector(hubRow(Hall)))
    driver.onQuery(SqlText.lockHub, () => Vector(hubRow(Hall)))
    driver.onQuery(SqlText.listHubs, () => Vector(hubRow(Hall)))
    driver.onUpdate(SqlText.insertHub, () => 1)
    driver.onUpdate(SqlText.updateMetricsUrl, () => 1)
    driver.onQuery(SqlText.hasChildren, () => Vector(Map(1 -> Boolean.box(false))))
    driver.onUpdate(SqlText.deleteHub, () => 1)
    driver.onQuery(SqlText.findSensor, () => Vector(sensorRow(Hall, living)))
    driver.onQuery(SqlText.listSensors, () => Vector(sensorRow(Hall, living)))
    driver.onQuery(SqlText.sensorsOfHub, () => Vector.empty)
    driver.onUpdate(SqlText.insertSensor, () => 1)
    driver.onQuery(SqlText.findSample, () => Vector(sampleRow(ts, sampleId, scrapeId)))
    driver.onQuery(SqlText.listSamples, () => Vector(sampleRow(ts, sampleId, scrapeId)))
    driver.onQuery(SqlText.latestSamples, () => Vector(sampleRow(ts, sampleId, scrapeId)))
    driver.onQuery(SqlText.latestSamplesForHub, () => Vector(sampleRow(ts, sampleId, scrapeId) + (6 -> living.value)))
    driver.onUpdate(SqlText.insertSample, () => 1)
    driver.onQuery(SqlText.findScrape, () => Vector(scrapeRow(scrapeId, "SUCCEEDED", Some(200), 1, 1, None, None, ts)))
    driver.onQuery(SqlText.listScrapes, () => Vector(scrapeRow(scrapeId, "SUCCEEDED", Some(200), 1, 1, None, None, ts)))
    driver.onUpdate(SqlText.insertScrape, () => 1)
    driver.onUpdate(SqlText.purgeKeys, () => 0)
    driver.onUpdate(SqlText.insertKey, () => 1)
    driver.onUpdate(SqlText.completeKey, () => 1)
    driver.onUpdate(SqlText.abandonKey, () => 1)
    driver.onUpdate(SqlText.insertCursor, () => 1)
    driver.onQuery(SqlText.findCursor, () => Vector(Map(1 -> "hubs", 2 -> "hubs", 3 -> "hall")))

    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)
    val hub = HubRecord(Hall, "http://127.0.0.1/metrics", Now, Now)

    assert(store.insertHub(hub, None) == Right(hub))
    assert(store.findHub(Hall) == Some(hub))
    assert(store.listHubs(None, 10) == Vector(hub))
    assert(store.listHubs(Some(Hall), 10) == Vector(hub))
    assert(store.updateMetricsUrl(Hall, "http://127.0.0.2/metrics", Now) == Some(hub))

    val missingUpdateDriver = new ScriptedJdbc
    missingUpdateDriver.onUpdate(SqlText.updateMetricsUrl, () => 0)
    assert(new TimescaleReadingStore(missingUpdateDriver.dataSource, new SequenceIds).updateMetricsUrl(Hall, "http://127.0.0.2/metrics", Now).isEmpty)

    assert(store.deleteHub(Hall, DeletePolicy.KeepChildren) == DeleteResult.Deleted)
    assert(store.findSensor(Hall, living).map(_.sensorId) == Some(living))
    assert(store.listSensors(Hall, None, 10).map(_.sensorId) == Vector(living))
    assert(store.listSensors(Hall, Some(living), 10).map(_.sensorId) == Vector(living))
    assert(store.latestSamples(Hall, living).map(_.sampleId) == Vector(sampleId))
    assert(store.latestSamplesForHub(Hall, Vector(living))(living).map(_.sampleId) == Vector(sampleId))
    assert(store.findSample(Hall, living, sampleId).map(_.sampleId) == Some(sampleId))

    val fullQuery = SampleQuery(
      Hall,
      living,
      SampleWindow(Some("mijia_temperature_celsius"), Some(Now), Some(Now.plusSeconds(60))),
      Some(SampleKey(Now, "mijia_temperature_celsius", sampleId)),
      10,
    )
    assert(store.listSamples(SampleQuery(Hall, living, SampleWindow(None, None, None), None, 10)).size == 1)
    assert(store.listSamples(fullQuery).size == 1)

    assert(store.findScrape(Hall, scrapeId).map(_.scrapeId) == Some(scrapeId))
    assert(store.listScrapes(Hall, None, 10).map(_.scrapeId) == Vector(scrapeId))
    assert(store.listScrapes(Hall, Some(ScrapeKey(Now, scrapeId)), 10).map(_.scrapeId) == Vector(scrapeId))

    val failedCommit = ScrapeCommit(
      Hall,
      scrapeId,
      ScrapeTimes(Now, Now, Now),
      "http://127.0.0.1/metrics",
      Left(ScrapeOutcome.Failed(ScrapeFailure.UpstreamUnavailable, None)),
    )
    assert(store.commitScrape(failedCommit, None).outcome == ScrapeOutcome.Failed(ScrapeFailure.UpstreamUnavailable, None))

    assert(store.claimIdempotency(Request) == IdempotencyClaim.Proceed)
    store.completeIdempotency(IdempotencyWrite(Key, 201, None, Array.emptyByteArray))
    store.completeIdempotency(IdempotencyWrite(Key, 201, Some("application/json"), Array[Byte](1, 2)))
    store.abandonIdempotency(Key)
    store.putCursor("tok", PageCursor("hubs", "hubs", "hall"), Now)
    assert(store.findCursor("tok") == Some(PageCursor("hubs", "hubs", "hall")))
  }

  private def awaitUninterruptibly(latch: CountDownLatch): Unit =
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WaitSeconds)
    var done = false
    while !done do
      val remaining = deadline - System.nanoTime()
      if remaining <= 0 then fail("Timed out waiting for statement.cancel().")
      try done = latch.await(remaining, TimeUnit.NANOSECONDS)
      catch case _: InterruptedException => ()

  private def hubRow(id: HubId): Map[Int, Any] =
    val ts = OffsetDateTime.ofInstant(Now, ZoneOffset.UTC)
    Map(1 -> id.value, 2 -> "http://127.0.0.1/metrics", 3 -> ts, 4 -> ts)

  private def sensorRow(hubId: HubId, sensorId: SensorId): Map[Int, Any] =
    Map(1 -> hubId.value, 2 -> sensorId.value, 3 -> sensorId.value, 4 -> "A4:C1:38:00:00:01")

  private def sampleRow(ts: OffsetDateTime, sampleId: ResourceId, scrapeId: ResourceId): Map[Int, Any] =
    Map(
      1 -> ts,
      2 -> sampleId.value,
      3 -> "mijia_temperature_celsius",
      4 -> Double.box(21.5),
      5 -> scrapeId.value,
    )

  private def scrapeRow(
      scrapeId: ResourceId,
      state: String,
      httpStatus: Option[Int],
      sensorCount: Int,
      sampleCount: Int,
      errorCode: Option[String],
      errorDetail: Option[String],
      ts: OffsetDateTime,
  ): Map[Int, Any] =
    Map(
      1 -> ts,
      2 -> Hall.value,
      3 -> scrapeId.value,
      4 -> state,
      5 -> ts,
      6 -> "http://127.0.0.1/metrics",
      7 -> httpStatus.map(Int.box).orNull,
      8 -> Int.box(sensorCount),
      9 -> Int.box(sampleCount),
      10 -> errorCode.orNull,
      11 -> errorDetail.orNull,
    )

  private def storedKeyRow(
      fp: RequestFingerprint,
      status: Option[Int],
      contentType: Option[String],
      body: Option[Array[Byte]],
  ): Map[Int, Any] =
    Map(
      1 -> fp.method,
      2 -> fp.path,
      3 -> fp.rawQuery,
      4 -> fp.bodySha256,
      5 -> status.map(Int.box).orNull,
      6 -> contentType.orNull,
      7 -> body.orNull,
    )

  /** Minimal dynamic-proxy JDBC double for deterministic store and cancellation unit tests. */
  private final class ScriptedJdbc:
    private val sqlLog = new CopyOnWriteArrayList[String]()
    private val updateHandlers = scala.collection.mutable.HashMap.empty[String, () => Int]
    private val queryHandlers = scala.collection.mutable.HashMap.empty[String, () => Vector[Map[Int, Any]]]
    val connectionsOpened = new AtomicInteger(0)
    val connectionsClosed = new AtomicInteger(0)
    val commits = new AtomicInteger(0)
    val rollbacks = new AtomicInteger(0)
    val autoCommitChanges = new AtomicInteger(0)
    val statementCancels = new AtomicInteger(0)
    val arraysCreated = new AtomicInteger(0)
    val arraysFreed = new AtomicInteger(0)
    val lastArrayElements = new AtomicReference[Vector[String]](Vector.empty)
    var onConnectionClose: () => Unit = () => ()
    var onStatementCancel: () => Unit = () => ()
    var failResultSetNext: Option[SQLException] = None
    var failResultSetClose: Option[SQLException] = None
    var failStatementClose: Option[SQLException] = None
    var failCommit: Option[SQLException] = None
    var failRollback: Option[SQLException] = None
    var failConnectionClose: Option[SQLException] = None

    def onUpdate(sql: String, run: () => Int): Unit = updateHandlers.update(sql, run)
    def onQuery(sql: String, run: () => Vector[Map[Int, Any]]): Unit = queryHandlers.update(sql, run)
    def executedSql: Vector[String] = sqlLog.asScala.toVector

    val dataSource: DataSource = proxy(classOf[DataSource]) { (method, _) =>
      method.getName match
        case "getConnection" =>
          connectionsOpened.incrementAndGet()
          newConnection()
        case other => throw UnsupportedOperationException(other)
    }

    private def newConnection(): Connection =
      proxy(classOf[Connection]) { (method, args) =>
        method.getName match
          case "setAutoCommit" =>
            autoCommitChanges.incrementAndGet()
            null
          case "createArrayOf" =>
            arraysCreated.incrementAndGet()
            val values = args(1).asInstanceOf[Array[AnyRef]].map(_.toString).toVector
            lastArrayElements.set(values)
            newSqlArray()
          case "prepareStatement" =>
            val sql = args(0).asInstanceOf[String]
            sqlLog.add(sql)
            newStatement(sql)
          case "commit" =>
            commits.incrementAndGet()
            failCommit.foreach(throw _)
            null
          case "rollback" =>
            rollbacks.incrementAndGet()
            failRollback.foreach(throw _)
            null
          case "close" =>
            connectionsClosed.incrementAndGet()
            onConnectionClose()
            failConnectionClose.foreach(throw _)
            null
          case other => throw UnsupportedOperationException(other)
      }

    private def newStatement(sql: String): PreparedStatement =
      val expectedPlaceholders = sql.count(_ == '?')
      val boundIndices = scala.collection.mutable.HashSet.empty[Int]
      def checkBindings(): Unit =
        val expected = (1 to expectedPlaceholders).toSet
        if boundIndices.toSet != expected then
          throw AssertionError(
            s"Placeholder mismatch for SQL [$sql]: expected indices $expected, got ${boundIndices.toSet}."
          )

      proxy(classOf[PreparedStatement]) { (method, args) =>
        method.getName match
          case "setString" | "setInt" | "setDouble" | "setBytes" | "setObject" | "setNull" | "setArray" =>
            val idx = args(0).asInstanceOf[Int]
            if idx < 1 || idx > expectedPlaceholders then
              throw AssertionError(s"Parameter index $idx out of bounds (1..$expectedPlaceholders) for SQL [$sql].")
            boundIndices += idx
            null
          case "executeUpdate" =>
            checkBindings()
            val count = updateHandlers.get(sql).map(_()).getOrElse(0)
            Int.box(count)
          case "executeQuery" =>
            checkBindings()
            val rows = queryHandlers.get(sql).map(_()).getOrElse(Vector.empty)
            newResultSet(rows)
          case "cancel" =>
            statementCancels.incrementAndGet()
            onStatementCancel()
            null
          case "close" =>
            failStatementClose.foreach(throw _)
            null
          case other => throw UnsupportedOperationException(other)
      }

    private def newSqlArray(): SqlArray =
      proxy(classOf[SqlArray]) { (method, _) =>
        method.getName match
          case "free" =>
            arraysFreed.incrementAndGet()
            null
          case other => throw UnsupportedOperationException(other)
      }

    private def newResultSet(rows: Vector[Map[Int, Any]]): ResultSet =
      val index = new AtomicInteger(-1)
      val lastWasNull = new AtomicBoolean(false)
      def column(args: Array[AnyRef]): Any =
        val value = rows(index.get).getOrElse(args(0).asInstanceOf[Int], null)
        lastWasNull.set(value == null)
        value

      proxy(classOf[ResultSet]) { (method, args) =>
        method.getName match
          case "next" =>
            failResultSetNext.foreach(throw _)
            Boolean.box(index.incrementAndGet() < rows.size)
          case "getString" | "getBytes" | "getObject" => column(args).asInstanceOf[AnyRef]
          case "getBoolean"                           => Boolean.box(column(args).asInstanceOf[Boolean])
          case "getDouble"                            => Double.box(column(args).asInstanceOf[Double])
          case "getInt" =>
            val v = column(args)
            Int.box(if v == null then 0 else v.asInstanceOf[Int])
          case "wasNull" => Boolean.box(lastWasNull.get)
          case "close" =>
            failResultSetClose.foreach(throw _)
            null
          case other => throw UnsupportedOperationException(other)
      }

    private def proxy[T](iface: Class[T])(handle: (Method, Array[AnyRef]) => AnyRef): T =
      val handler: InvocationHandler = (_, method, rawArgs) =>
        val args = if rawArgs == null then Array.empty[AnyRef] else rawArgs
        method.getName match
          case "toString" => iface.getSimpleName
          case "hashCode" => Int.box(System.identityHashCode(this))
          case "equals"   => Boolean.box(false)
          case _          => handle(method, args)
      iface.cast(Proxy.newProxyInstance(iface.getClassLoader, Array(iface), handler))
