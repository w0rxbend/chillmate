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
import com.worxbend.chillmate.platform.domain.ScrapeRecord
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
import java.sql.Types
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

  test("claimIdempotency fails fast with IllegalStateException on corrupt half-populated idempotency rows") {
    val body = """{"ok":true}""".getBytes(StandardCharsets.UTF_8)
    val corruptRows = Vector(
      storedKeyRow(Fingerprint, Some(201), Some("application/json"), None),
      storedKeyRow(Fingerprint, Some(201), None, None),
      storedKeyRow(Fingerprint, None, None, Some(body)),
      storedKeyRow(Fingerprint, None, Some("application/json"), Some(body)),
      storedKeyRow(Fingerprint, None, Some("application/json"), None),
    )
    corruptRows.foreach { row =>
      val driver = new ScriptedJdbc
      driver.onUpdate(SqlText.purgeKeys, () => 0)
      driver.onUpdate(SqlText.insertKey, () => 0)
      driver.onQuery(SqlText.findKey, () => Vector(row))
      val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)
      val err = intercept[IllegalStateException](store.claimIdempotency(Request))
      assert(err.getMessage == "Stored idempotency key has an inconsistent response state.")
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

    val cascaded = new ScriptedJdbc
    cascaded.onQuery(SqlText.lockHub, () => Vector(hubRow(Hall)))
    cascaded.onUpdate(SqlText.deleteHub, () => 1)
    val cascadedStore = new TimescaleReadingStore(cascaded.dataSource, new SequenceIds)

    assert(cascadedStore.deleteHub(Hall, DeletePolicy.Cascade) == DeleteResult.Deleted)
    assert(cascaded.executedSql == Vector(SqlText.lockHub, SqlText.deleteHub))
    assert(cascaded.bindingsFor(SqlText.deleteHub) == Vector(Map(1 -> BoundParam.Value(Hall.value))))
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
      Right(Vector(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:00:00:01", 21.5))),
    )
    val writer = Some((_: ScrapeRecord) =>
      IdempotencyWrite(Key, 201, Some("application/json"), Array.emptyByteArray)
    )

    val saved = store.commitScrape(commit, writer)
    assert(
      saved == ScrapeRecord(
        Hall,
        commit.scrapeId,
        Now,
        Now,
        "http://127.0.0.1/metrics",
        ScrapeOutcome.Succeeded(1, 1),
      )
    )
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
    val ts = OffsetDateTime.ofInstant(Now, ZoneOffset.UTC)
    assert(
      driver.bindingsFor(SqlText.insertSensor) == Vector(
        Map(
          1 -> BoundParam.Value(Hall.value),
          2 -> BoundParam.Value("living-room"),
          3 -> BoundParam.Value("living-room"),
          4 -> BoundParam.Value("A4:C1:38:00:00:01"),
        )
      )
    )
    assert(
      driver.bindingsFor(SqlText.insertSample) == Vector(
        Map(
          1 -> BoundParam.Value(ts),
          2 -> BoundParam.Value(Hall.value),
          3 -> BoundParam.Value("living-room"),
          4 -> BoundParam.Value("00000000000000000001"),
          5 -> BoundParam.Value("mijia_temperature_celsius"),
          6 -> BoundParam.Value(Double.box(21.5)),
          7 -> BoundParam.Value(commit.scrapeId.value),
        )
      )
    )
    assert(
      driver.bindingsFor(SqlText.insertScrape) == Vector(
        Map(
          1 -> BoundParam.Value(ts),
          2 -> BoundParam.Value(Hall.value),
          3 -> BoundParam.Value(commit.scrapeId.value),
          4 -> BoundParam.Value("SUCCEEDED"),
          5 -> BoundParam.Value(ts),
          6 -> BoundParam.Value("http://127.0.0.1/metrics"),
          7 -> BoundParam.Value(Int.box(200)),
          8 -> BoundParam.Value(Int.box(1)),
          9 -> BoundParam.Value(Int.box(1)),
          10 -> BoundParam.Null(Types.VARCHAR),
          11 -> BoundParam.Null(Types.VARCHAR),
        )
      )
    )
  }

  test("commitScrape records SensorConflict without inserting sensors or samples") {
    val driver = new ScriptedJdbc
    val living = SensorId.trusted("living-room")
    driver.onQuery(SqlText.lockHub, () => Vector(hubRow(Hall)))
    driver.onQuery(SqlText.sensorsOfHub, () => Vector(sensorRow(Hall, living)))
    driver.onUpdate(SqlText.insertScrape, () => 1)
    driver.onUpdate(SqlText.completeKey, () => 1)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)
    val commit = ScrapeCommit(
      Hall,
      ResourceId.trusted("00000000000000000001"),
      ScrapeTimes(Now, Now, Now),
      "http://127.0.0.1/metrics",
      Right(Vector(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:00:00:02", 21.5))),
    )
    val writer = Some((_: ScrapeRecord) =>
      IdempotencyWrite(Key, 201, Some("application/json"), Array.emptyByteArray)
    )

    val saved = store.commitScrape(commit, writer)
    assert(
      saved == ScrapeRecord(
        Hall,
        commit.scrapeId,
        Now,
        Now,
        "http://127.0.0.1/metrics",
        ScrapeOutcome.sensorConflict,
      )
    )
    assert(
      driver.executedSql == Vector(
        SqlText.lockHub,
        SqlText.sensorsOfHub,
        SqlText.insertScrape,
        SqlText.completeKey,
      )
    )
    val ts = OffsetDateTime.ofInstant(Now, ZoneOffset.UTC)
    assert(
      driver.bindingsFor(SqlText.insertScrape) == Vector(
        Map(
          1 -> BoundParam.Value(ts),
          2 -> BoundParam.Value(Hall.value),
          3 -> BoundParam.Value(commit.scrapeId.value),
          4 -> BoundParam.Value("FAILED"),
          5 -> BoundParam.Value(ts),
          6 -> BoundParam.Value("http://127.0.0.1/metrics"),
          7 -> BoundParam.Value(Int.box(200)),
          8 -> BoundParam.Value(Int.box(0)),
          9 -> BoundParam.Value(Int.box(0)),
          10 -> BoundParam.Value("SENSOR_CONFLICT"),
          11 -> BoundParam.Value("A sensor id on this hub is already stored with a different MAC."),
        )
      )
    )
  }

  test("commitScrapeIfPresent returns None without writes when parent hub row is missing") {
    val driver = new ScriptedJdbc
    driver.onQuery(SqlText.lockHub, () => Vector.empty)
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)
    val commit = ScrapeCommit(
      Hall,
      ResourceId.trusted("00000000000000000001"),
      ScrapeTimes(Now, Now, Now),
      "http://127.0.0.1/metrics",
      Right(Vector(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:00:00:01", 21.5))),
    )
    val writerCalled = new AtomicBoolean(false)
    val writer = Some((_: ScrapeRecord) => {
      writerCalled.set(true)
      IdempotencyWrite(Key, 201, Some("application/json"), Array.emptyByteArray)
    })

    assert(store.commitScrapeIfPresent(commit, writer).isEmpty)
    assert(!writerCalled.get())
    assert(driver.executedSql == Vector(SqlText.lockHub))
    assert(driver.commits.get == 1)
    assert(driver.rollbacks.get == 0)
  }

  test("commitScrapeIfPresent writes rows and completes key when parent hub row is present") {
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
      Right(Vector(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:00:00:01", 21.5))),
    )
    val writer = Some((_: ScrapeRecord) =>
      IdempotencyWrite(Key, 201, Some("application/json"), Array.emptyByteArray)
    )

    val saved = store.commitScrapeIfPresent(commit, writer)
    assert(
      saved == Some(
        ScrapeRecord(
          Hall,
          commit.scrapeId,
          Now,
          Now,
          "http://127.0.0.1/metrics",
          ScrapeOutcome.Succeeded(1, 1),
        )
      )
    )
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
    assert(driver.commits.get == 1)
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

  test("cancelling a Fiber tolerates SQLException thrown by statement.cancel()") {
    val driver = new ScriptedJdbc
    val inQuery = new CountDownLatch(1)
    val cancelled = new CountDownLatch(1)
    val done = new CountDownLatch(1)
    val workerThread = new AtomicReference[Thread]()
    val closeThread = new AtomicReference[Thread]()
    val caught = new AtomicReference[Option[Throwable]](None)
    driver.failStatementCancel = Some(SQLException("cancel not supported"))
    driver.onConnectionClose = () => closeThread.set(Thread.currentThread())
    driver.onStatementCancel = () => cancelled.countDown()
    driver.onQuery(
      SqlText.findHub,
      () =>
        inQuery.countDown()
        awaitUninterruptibly(cancelled)
        Vector(hubRow(Hall))
      ,
    )
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    val fiber = Fiber {
      try
        workerThread.set(Thread.currentThread())
        try
          val _ = store.findHub(Hall)
        catch case err: Throwable => caught.set(Some(err))
      finally done.countDown()
    }
    assert(inQuery.await(WaitSeconds, TimeUnit.SECONDS))
    fiber.cancel()
    assert(done.await(WaitSeconds, TimeUnit.SECONDS))

    assert(driver.statementCancels.get == 1)
    assert(caught.get.exists(_.isInstanceOf[FiberCancelledException]))
    assert(driver.connectionsClosed.get == 1)
    assert(closeThread.get eq workerThread.get)
  }

  test("cancelling a Fiber before commit rolls back insertHub without committing") {
    val driver = new ScriptedJdbc
    val inUpdate = new CountDownLatch(1)
    val cancelled = new CountDownLatch(1)
    val done = new CountDownLatch(1)
    val thrown = new AtomicReference[Option[Throwable]](None)
    driver.onStatementCancel = () => cancelled.countDown()
    driver.onUpdate(
      SqlText.insertHub,
      () =>
        inUpdate.countDown()
        awaitUninterruptibly(cancelled)
        1
      ,
    )
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)
    val hub = HubRecord(Hall, "http://127.0.0.1/metrics", Now, Now)

    val fiber = Fiber {
      try
        try
          val _ = store.insertHub(hub, None)
        catch case err: Throwable => thrown.set(Some(err))
      finally done.countDown()
    }
    assert(inUpdate.await(WaitSeconds, TimeUnit.SECONDS))
    fiber.cancel()
    assert(done.await(WaitSeconds, TimeUnit.SECONDS))

    assert(thrown.get.exists(_.isInstanceOf[FiberCancelledException]))
    assert(driver.commits.get == 0)
    assert(driver.rollbacks.get == 1)
    assert(driver.connectionsClosed.get == 1)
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

  test("latestSamples sorts returned rows by Families.order") {
    val living = SensorId.trusted("living-room")
    val ts = OffsetDateTime.ofInstant(Now, ZoneOffset.UTC)
    val driver = new ScriptedJdbc
    driver.onQuery(
      SqlText.latestSamples,
      () =>
        Vector(
          Map(1 -> ts, 2 -> "00000000000000000003", 3 -> "mijia_rssi_dbm", 4 -> Double.box(-65.0), 5 -> "00000000000000000010"),
          Map(1 -> ts, 2 -> "00000000000000000002", 3 -> "mijia_humidity_percent", 4 -> Double.box(48.0), 5 -> "00000000000000000010"),
          Map(1 -> ts, 2 -> "00000000000000000001", 3 -> "mijia_temperature_celsius", 4 -> Double.box(22.1), 5 -> "00000000000000000010"),
        ),
    )
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    val latest = store.latestSamples(Hall, living)
    assert(
      latest.map(_.metric) ==
        Vector("mijia_temperature_celsius", "mijia_humidity_percent", "mijia_rssi_dbm")
    )
    assert(
      driver.bindingsFor(SqlText.latestSamples) ==
        Vector(Map(1 -> BoundParam.Value(Hall.value), 2 -> BoundParam.Value(living.value)))
    )
  }

  test("latestSamplesForHub propagates SqlArray.free errors and attaches them as suppressed on query failure") {
    val living = SensorId.trusted("living-room")

    val freeOnlyErr = SQLException("array free failed")
    val okDriver = new ScriptedJdbc
    okDriver.onQuery(SqlText.latestSamplesForHub, () => Vector.empty)
    okDriver.failArrayFree = Some(freeOnlyErr)
    val okStore = new TimescaleReadingStore(okDriver.dataSource, new SequenceIds)
    val caughtFree = intercept[SQLException](okStore.latestSamplesForHub(Hall, Vector(living)))
    assert(caughtFree eq freeOnlyErr)
    assert(okDriver.arraysFreed.get == 1)
    assert(okDriver.connectionsClosed.get == 1)

    val primary = SQLException("query failed")
    val stmtClose = SQLException("statement close failed")
    val arrayFree = SQLException("array free also failed")
    val connClose = SQLException("connection close failed")
    val failDriver = new ScriptedJdbc
    failDriver.onQuery(SqlText.latestSamplesForHub, () => throw primary)
    failDriver.failStatementClose = Some(stmtClose)
    failDriver.failArrayFree = Some(arrayFree)
    failDriver.failConnectionClose = Some(connClose)
    val failStore = new TimescaleReadingStore(failDriver.dataSource, new SequenceIds)
    val caughtPrimary = intercept[SQLException](failStore.latestSamplesForHub(Hall, Vector(living)))
    assert(caughtPrimary eq primary)
    assert(caughtPrimary.getSuppressed.toVector == Vector(stmtClose, arrayFree, connClose))
    assert(failDriver.arraysFreed.get == 1)
    assert(failDriver.connectionsClosed.get == 1)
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

    val cursor = PageCursor("hubs", "hubs", "hall")
    val caught = intercept[SQLException](store.putCursor("tok", cursor, Now))
    assert(caught eq primary)
    assert(driver.rollbacks.get == 1)
    assert(caught.getSuppressed.toVector == Vector(rollbackErr, connClose))
  }

  test("JdbcSession.transaction rolls back on InterruptedException, restores interrupt flag, and preserves suppressed errors") {
    val primary = new InterruptedException("interrupted inside tx")
    val rollbackErr = SQLException("rollback failed")
    val connClose = SQLException("connection close failed")

    val driver = new ScriptedJdbc
    val interruptedDuringRollback = new AtomicBoolean(true)
    val interruptedDuringClose = new AtomicBoolean(true)
    driver.onRollback = () => interruptedDuringRollback.set(Thread.currentThread().isInterrupted)
    driver.onConnectionClose = () => interruptedDuringClose.set(Thread.currentThread().isInterrupted)
    driver.failRollback = Some(rollbackErr)
    driver.failConnectionClose = Some(connClose)
    val session = new JdbcSession(driver.dataSource)

    val caught = new AtomicReference[Throwable]()
    val interruptedAfter = new AtomicBoolean(false)
    val worker = new Thread(() => {
      try
        session.transaction { _ =>
          // Even if the interrupt flag is set when InterruptedException is raised, rollback and close run cleared.
          Thread.currentThread().interrupt()
          throw primary
        }
      catch
        case err: Throwable =>
          interruptedAfter.set(Thread.currentThread().isInterrupted)
          caught.set(err)
    })
    worker.start()
    worker.join(TimeUnit.SECONDS.toMillis(WaitSeconds))
    assert(!worker.isAlive)
    assert(caught.get() eq primary)
    assert(!interruptedDuringRollback.get())
    assert(!interruptedDuringClose.get())
    assert(interruptedAfter.get())
    assert(driver.autoCommitChanges.get == 1)
    assert(driver.commits.get == 0)
    assert(driver.rollbacks.get == 1)
    assert(driver.connectionsClosed.get == 1)
    assert(caught.get().getSuppressed.toVector == Vector(rollbackErr, connClose))
  }

  test("JdbcSession.readOnly closes connection with interrupt flag cleared and restores it after close") {
    val primary = new InterruptedException("interrupted inside readOnly")
    val driver = new ScriptedJdbc
    val interruptedDuringClose = new AtomicBoolean(true)
    driver.onConnectionClose = () => interruptedDuringClose.set(Thread.currentThread().isInterrupted)
    val session = new JdbcSession(driver.dataSource)

    val caught = new AtomicReference[Throwable]()
    val interruptedAfter = new AtomicBoolean(false)
    val worker = new Thread(() => {
      try
        session.readOnly { _ =>
          Thread.currentThread().interrupt()
          throw primary
        }
      catch
        case err: Throwable =>
          interruptedAfter.set(Thread.currentThread().isInterrupted)
          caught.set(err)
    })
    worker.start()
    worker.join(TimeUnit.SECONDS.toMillis(WaitSeconds))
    assert(!worker.isAlive)
    assert(caught.get() eq primary)
    assert(!interruptedDuringClose.get())
    assert(interruptedAfter.get())
    assert(driver.connectionsClosed.get == 1)
  }

  test("JdbcSession.selectOne and queryOne read at most one row without draining extra rows") {
    val driver = new ScriptedJdbc
    driver.onQuery(SqlText.findHub, () => Vector(hubRow(Hall), hubRow(HubId.trusted("attic"))))
    val session = new JdbcSession(driver.dataSource)

    val fetched = session.queryOne(SqlText.findHub, _.setString(1, Hall.value), StoreCodecs.readHub)
    assert(fetched.map(_.id) == Some(Hall))
    assert(driver.resultSetNextCalls.get == 1)

    val emptyDriver = new ScriptedJdbc
    emptyDriver.onQuery(SqlText.findHub, () => Vector.empty)
    val emptySession = new JdbcSession(emptyDriver.dataSource)
    assert(emptySession.queryOne(SqlText.findHub, _.setString(1, Hall.value), StoreCodecs.readHub).isEmpty)
    assert(emptyDriver.resultSetNextCalls.get == 1)
  }

  test("cancelling a Fiber tolerates NonFatal RuntimeException thrown by statement.cancel()") {
    val driver = new ScriptedJdbc
    val inQuery = new CountDownLatch(1)
    val cancelled = new CountDownLatch(1)
    val done = new CountDownLatch(1)
    val caught = new AtomicReference[Option[Throwable]](None)
    driver.failStatementCancel = Some(new IllegalStateException("driver cancel bug"))
    driver.onStatementCancel = () => cancelled.countDown()
    driver.onQuery(
      SqlText.findHub,
      () =>
        inQuery.countDown()
        awaitUninterruptibly(cancelled)
        Vector(hubRow(Hall))
      ,
    )
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    val fiber = Fiber {
      try
        try
          val _ = store.findHub(Hall)
        catch case err: Throwable => caught.set(Some(err))
      finally done.countDown()
    }
    assert(inQuery.await(WaitSeconds, TimeUnit.SECONDS))
    fiber.cancel()
    assert(done.await(WaitSeconds, TimeUnit.SECONDS))

    assert(driver.statementCancels.get == 1)
    assert(caught.get.exists(_.isInstanceOf[FiberCancelledException]))
    assert(driver.connectionsClosed.get == 1)
  }

  test("statement.cancel() and statement.close() serialize via StatementHandle and never overlap") {
    val driver = new ScriptedJdbc
    val inQuery = new CountDownLatch(1)
    val cancelStarted = new CountDownLatch(1)
    val allowCancelFinish = new CountDownLatch(1)
    val done = new CountDownLatch(1)
    val cancelActive = new AtomicBoolean(false)
    val overlapped = new AtomicBoolean(false)

    driver.onStatementCancel = () => {
      cancelActive.set(true)
      cancelStarted.countDown()
      awaitUninterruptibly(allowCancelFinish)
      cancelActive.set(false)
    }
    driver.onStatementClose = () => {
      if cancelActive.get() then overlapped.set(true)
    }
    driver.onQuery(
      SqlText.findHub,
      () =>
        inQuery.countDown()
        awaitUninterruptibly(cancelStarted)
        Vector(hubRow(Hall))
      ,
    )
    val store = new TimescaleReadingStore(driver.dataSource, new SequenceIds)

    val fiber = Fiber {
      try
        try
          val _ = store.findHub(Hall)
        catch case _: FiberCancelledException => ()
      finally done.countDown()
    }
    assert(inQuery.await(WaitSeconds, TimeUnit.SECONDS))
    val cancelThread = new Thread(() => fiber.cancel())
    cancelThread.start()
    assert(cancelStarted.await(WaitSeconds, TimeUnit.SECONDS))
    // Give the worker thread a chance to reach handle.close() while cancel() holds the handle lock.
    Thread.sleep(20L)
    allowCancelFinish.countDown()
    cancelThread.join(TimeUnit.SECONDS.toMillis(WaitSeconds))
    assert(!cancelThread.isAlive)
    assert(done.await(WaitSeconds, TimeUnit.SECONDS))

    assert(!overlapped.get())
    assert(driver.statementCancels.get == 1)
    assert(driver.connectionsClosed.get == 1)
  }

  test("JdbcSession.transaction rolls back on FiberCancelledException and fatal Error") {
    val cancelDriver = new ScriptedJdbc
    val session = new JdbcSession(cancelDriver.dataSource)
    val entered = new CountDownLatch(1)
    val proceed = new CountDownLatch(1)
    val done = new CountDownLatch(1)
    val thrown = new AtomicReference[Option[Throwable]](None)

    val fiber = Fiber {
      try
        try
          session.transaction { _ =>
            entered.countDown()
            try proceed.await(WaitSeconds, TimeUnit.SECONDS)
            catch case _: InterruptedException => ()
            "not-committed"
          }
        catch case err: Throwable => thrown.set(Some(err))
      finally done.countDown()
    }
    assert(entered.await(WaitSeconds, TimeUnit.SECONDS))
    fiber.cancel()
    proceed.countDown()
    assert(done.await(WaitSeconds, TimeUnit.SECONDS))

    assert(thrown.get.exists(_.isInstanceOf[FiberCancelledException]))
    assert(cancelDriver.autoCommitChanges.get == 1)
    assert(cancelDriver.commits.get == 0)
    assert(cancelDriver.rollbacks.get == 1)
    assert(cancelDriver.connectionsClosed.get == 1)

    val errorDriver = new ScriptedJdbc
    val errorSession = new JdbcSession(errorDriver.dataSource)
    val fatal = new AssertionError("boom")
    val caughtFatal = intercept[AssertionError](errorSession.transaction(_ => throw fatal))
    assert(caughtFatal eq fatal)
    assert(errorDriver.autoCommitChanges.get == 1)
    assert(errorDriver.commits.get == 0)
    assert(errorDriver.rollbacks.get == 1)
    assert(errorDriver.connectionsClosed.get == 1)
  }

  test("abandonIdempotency succeeds on a cancelled Fiber and clears/restores thread interrupt status") {
    val fiberDriver = new ScriptedJdbc
    fiberDriver.onUpdate(SqlText.abandonKey, () => 1)
    val fiberStore = new TimescaleReadingStore(fiberDriver.dataSource, new SequenceIds)
    val entered = new CountDownLatch(1)
    val proceed = new CountDownLatch(1)
    val done = new CountDownLatch(1)
    val fiberError = new AtomicReference[Option[Throwable]](None)

    val fiber = Fiber {
      try
        entered.countDown()
        try proceed.await(WaitSeconds, TimeUnit.SECONDS)
        catch case _: InterruptedException => ()
        try fiberStore.abandonIdempotency(Key)
        catch case err: Throwable => fiberError.set(Some(err))
      finally done.countDown()
    }
    assert(entered.await(WaitSeconds, TimeUnit.SECONDS))
    fiber.cancel()
    proceed.countDown()
    assert(done.await(WaitSeconds, TimeUnit.SECONDS))

    assert(fiberError.get.isEmpty)
    assert(fiberDriver.executedSql == Vector(SqlText.abandonKey))
    assert(fiberDriver.commits.get == 1)
    assert(fiberDriver.rollbacks.get == 0)
    assert(fiberDriver.connectionsClosed.get == 1)

    // Pre-interrupted thread: interrupt flag is cleared during connection/SQL execution and restored on exit.
    val intDriver = new ScriptedJdbc
    val interruptedOnConnect = new AtomicBoolean(true)
    val interruptedOnUpdate = new AtomicBoolean(true)
    intDriver.onGetConnection = () => interruptedOnConnect.set(Thread.currentThread().isInterrupted)
    intDriver.onUpdate(
      SqlText.abandonKey,
      () =>
        interruptedOnUpdate.set(Thread.currentThread().isInterrupted)
        1,
    )
    val intStore = new TimescaleReadingStore(intDriver.dataSource, new SequenceIds)
    val interruptedAfterSuccess = new AtomicBoolean(false)
    val workerError = new AtomicReference[Throwable]()
    val worker = new Thread(() => {
      Thread.currentThread().interrupt()
      try
        intStore.abandonIdempotency(Key)
        interruptedAfterSuccess.set(Thread.currentThread().isInterrupted)
      catch case err: Throwable => workerError.set(err)
    })
    worker.start()
    worker.join(TimeUnit.SECONDS.toMillis(WaitSeconds))
    assert(!worker.isAlive)
    assert(workerError.get() == null)
    assert(!interruptedOnConnect.get())
    assert(!interruptedOnUpdate.get())
    assert(interruptedAfterSuccess.get())
    assert(intDriver.commits.get == 1)
    assert(intDriver.autoCommitChanges.get == 1)

    // Even when abandonIdempotency fails with SQLException on an interrupted thread, interrupt flag is restored.
    val failDriver = new ScriptedJdbc
    val sqlError = SQLException("abandon db down")
    failDriver.onUpdate(SqlText.abandonKey, () => throw sqlError)
    val failStore = new TimescaleReadingStore(failDriver.dataSource, new SequenceIds)
    val caughtOnInterrupted = new AtomicReference[Throwable]()
    val interruptedAfterFailure = new AtomicBoolean(false)
    val failWorker = new Thread(() => {
      Thread.currentThread().interrupt()
      try failStore.abandonIdempotency(Key)
      catch
        case err: Throwable =>
          interruptedAfterFailure.set(Thread.currentThread().isInterrupted)
          caughtOnInterrupted.set(err)
    })
    failWorker.start()
    failWorker.join(TimeUnit.SECONDS.toMillis(WaitSeconds))
    assert(!failWorker.isAlive)
    assert(caughtOnInterrupted.get() eq sqlError)
    assert(interruptedAfterFailure.get())
    assert(failDriver.rollbacks.get == 1)
    assert(failDriver.connectionsClosed.get == 1)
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

  test("StoreCodecs validates stored metrics_url with redaction and rejects null idempotency body digests") {
    val ts = OffsetDateTime.ofInstant(Now, ZoneOffset.UTC)
    val scrapeId = ResourceId.trusted("00000000000000000042")

    Vector("http://user:top-secret@127.0.0.1/metrics", "https://127.0.0.1/metrics", null).foreach { badUrl =>
      val hubDriver = new ScriptedJdbc
      hubDriver.onQuery(SqlText.findHub, () => Vector(hubRow(Hall) + (2 -> badUrl)))
      val hubStore = new TimescaleReadingStore(hubDriver.dataSource, new SequenceIds)
      val hubErr = intercept[IllegalArgumentException](hubStore.findHub(Hall))
      assert(hubErr.getMessage == "Invalid MetricsUrl.")

      val scrapeDriver = new ScriptedJdbc
      scrapeDriver.onQuery(
        SqlText.findScrape,
        () => Vector(scrapeRow(scrapeId, "SUCCEEDED", Some(200), 1, 1, None, None, ts) + (6 -> badUrl)),
      )
      val scrapeStore = new TimescaleReadingStore(scrapeDriver.dataSource, new SequenceIds)
      val scrapeErr = intercept[IllegalArgumentException](scrapeStore.findScrape(Hall, scrapeId))
      assert(scrapeErr.getMessage == "Invalid MetricsUrl.")
    }

    val nullDigestRow = storedKeyRow(Fingerprint, None, None, None) + (4 -> null)
    val keyDriver = new ScriptedJdbc
    keyDriver.onUpdate(SqlText.purgeKeys, () => 0)
    keyDriver.onUpdate(SqlText.insertKey, () => 0)
    keyDriver.onQuery(SqlText.findKey, () => Vector(nullDigestRow))
    val keyStore = new TimescaleReadingStore(keyDriver.dataSource, new SequenceIds)
    val keyErr = intercept[IllegalStateException](keyStore.claimIdempotency(Request))
    assert(keyErr.getMessage == "Stored idempotency key is missing its body digest.")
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

    assert(
      driver.bindingsFor(SqlText.listHubs) == Vector(
        Map(1 -> BoundParam.Null(Types.VARCHAR), 2 -> BoundParam.Null(Types.VARCHAR), 3 -> BoundParam.Value(Int.box(10))),
        Map(1 -> BoundParam.Value("1"), 2 -> BoundParam.Value(Hall.value), 3 -> BoundParam.Value(Int.box(10))),
      )
    )
    assert(
      driver.bindingsFor(SqlText.listSensors) == Vector(
        Map(
          1 -> BoundParam.Value(Hall.value),
          2 -> BoundParam.Null(Types.VARCHAR),
          3 -> BoundParam.Null(Types.VARCHAR),
          4 -> BoundParam.Value(Int.box(10)),
        ),
        Map(
          1 -> BoundParam.Value(Hall.value),
          2 -> BoundParam.Value("1"),
          3 -> BoundParam.Value(living.value),
          4 -> BoundParam.Value(Int.box(10)),
        ),
      )
    )
    val endTs = OffsetDateTime.ofInstant(Now.plusSeconds(60), ZoneOffset.UTC)
    assert(
      driver.bindingsFor(SqlText.listSamples) == Vector(
        Map(
          1 -> BoundParam.Value(Hall.value),
          2 -> BoundParam.Value(living.value),
          3 -> BoundParam.Null(Types.VARCHAR),
          4 -> BoundParam.Null(Types.VARCHAR),
          5 -> BoundParam.Null(Types.VARCHAR),
          6 -> BoundParam.Null(Types.TIMESTAMP_WITH_TIMEZONE),
          7 -> BoundParam.Null(Types.VARCHAR),
          8 -> BoundParam.Null(Types.TIMESTAMP_WITH_TIMEZONE),
          9 -> BoundParam.Null(Types.VARCHAR),
          10 -> BoundParam.Null(Types.TIMESTAMP_WITH_TIMEZONE),
          11 -> BoundParam.Null(Types.VARCHAR),
          12 -> BoundParam.Null(Types.VARCHAR),
          13 -> BoundParam.Value(Int.box(10)),
        ),
        Map(
          1 -> BoundParam.Value(Hall.value),
          2 -> BoundParam.Value(living.value),
          3 -> BoundParam.Value("1"),
          4 -> BoundParam.Value("mijia_temperature_celsius"),
          5 -> BoundParam.Value("1"),
          6 -> BoundParam.Value(ts),
          7 -> BoundParam.Value("1"),
          8 -> BoundParam.Value(endTs),
          9 -> BoundParam.Value("1"),
          10 -> BoundParam.Value(ts),
          11 -> BoundParam.Value("mijia_temperature_celsius"),
          12 -> BoundParam.Value(sampleId.value),
          13 -> BoundParam.Value(Int.box(10)),
        ),
      )
    )
    assert(
      driver.bindingsFor(SqlText.listScrapes) == Vector(
        Map(
          1 -> BoundParam.Value(Hall.value),
          2 -> BoundParam.Null(Types.VARCHAR),
          3 -> BoundParam.Null(Types.TIMESTAMP_WITH_TIMEZONE),
          4 -> BoundParam.Null(Types.VARCHAR),
          5 -> BoundParam.Value(Int.box(10)),
        ),
        Map(
          1 -> BoundParam.Value(Hall.value),
          2 -> BoundParam.Value("1"),
          3 -> BoundParam.Value(ts),
          4 -> BoundParam.Value(scrapeId.value),
          5 -> BoundParam.Value(Int.box(10)),
        ),
      )
    )
    assert(
      driver.bindingsFor(SqlText.insertScrape) == Vector(
        Map(
          1 -> BoundParam.Value(ts),
          2 -> BoundParam.Value(Hall.value),
          3 -> BoundParam.Value(scrapeId.value),
          4 -> BoundParam.Value("FAILED"),
          5 -> BoundParam.Value(ts),
          6 -> BoundParam.Value("http://127.0.0.1/metrics"),
          7 -> BoundParam.Null(Types.INTEGER),
          8 -> BoundParam.Value(Int.box(0)),
          9 -> BoundParam.Value(Int.box(0)),
          10 -> BoundParam.Value("UPSTREAM_UNAVAILABLE"),
          11 -> BoundParam.Value("The hub could not be reached."),
        )
      )
    )
    assert(
      driver.bindingsFor(SqlText.completeKey) == Vector(
        Map(
          1 -> BoundParam.Value(Int.box(201)),
          2 -> BoundParam.Null(Types.VARCHAR),
          3 -> BoundParam.Bytes(Vector.empty),
          4 -> BoundParam.Value(Key),
        ),
        Map(
          1 -> BoundParam.Value(Int.box(201)),
          2 -> BoundParam.Value("application/json"),
          3 -> BoundParam.Bytes(Vector[Byte](1, 2)),
          4 -> BoundParam.Value(Key),
        ),
      )
    )
    assert(
      driver.bindingsFor(SqlText.insertCursor) == Vector(
        Map(
          1 -> BoundParam.Value("tok"),
          2 -> BoundParam.Value("hubs"),
          3 -> BoundParam.Value("hubs"),
          4 -> BoundParam.Value("hall"),
          5 -> BoundParam.Value(ts),
        )
      )
    )
    assert(
      driver.bindingsFor(SqlText.latestSamplesForHub) == Vector(
        Map(
          1 -> BoundParam.Value(Hall.value),
          2 -> BoundParam.ArrayParam(Vector(living.value)),
        )
      )
    )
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

  private enum BoundParam:
    case Value(value: Any)
    case Bytes(bytes: Vector[Byte])
    case Null(sqlType: Int)
    case ArrayParam(values: Vector[String])

  /** Minimal dynamic-proxy JDBC double for deterministic store and cancellation unit tests. */
  private final class ScriptedJdbc:
    private val sqlLog = new CopyOnWriteArrayList[String]()
    private val bindingLog = new CopyOnWriteArrayList[(String, Map[Int, BoundParam])]()
    private val arrayElements = new java.util.IdentityHashMap[SqlArray, Vector[String]]()
    private val updateHandlers = scala.collection.mutable.HashMap.empty[String, () => Int]
    private val queryHandlers = scala.collection.mutable.HashMap.empty[String, () => Vector[Map[Int, Any]]]
    val connectionsOpened = new AtomicInteger(0)
    val connectionsClosed = new AtomicInteger(0)
    val commits = new AtomicInteger(0)
    val rollbacks = new AtomicInteger(0)
    val autoCommitChanges = new AtomicInteger(0)
    val statementCancels = new AtomicInteger(0)
    val resultSetNextCalls = new AtomicInteger(0)
    val arraysCreated = new AtomicInteger(0)
    val arraysFreed = new AtomicInteger(0)
    val lastArrayElements = new AtomicReference[Vector[String]](Vector.empty)
    var onGetConnection: () => Unit = () => ()
    var onRollback: () => Unit = () => ()
    var onConnectionClose: () => Unit = () => ()
    var onStatementCancel: () => Unit = () => ()
    var onStatementClose: () => Unit = () => ()
    var failResultSetNext: Option[SQLException] = None
    var failResultSetClose: Option[SQLException] = None
    var failStatementCancel: Option[Throwable] = None
    var failStatementClose: Option[SQLException] = None
    var failArrayFree: Option[SQLException] = None
    var failCommit: Option[SQLException] = None
    var failRollback: Option[SQLException] = None
    var failConnectionClose: Option[SQLException] = None

    def onUpdate(sql: String, run: () => Int): Unit = updateHandlers.update(sql, run)
    def onQuery(sql: String, run: () => Vector[Map[Int, Any]]): Unit = queryHandlers.update(sql, run)
    def executedSql: Vector[String] = sqlLog.asScala.toVector
    def bindingsFor(sql: String): Vector[Map[Int, BoundParam]] =
      bindingLog.asScala.collect { case (recordedSql, params) if recordedSql == sql => params }.toVector

    val dataSource: DataSource = proxy(classOf[DataSource]) { (method, _) =>
      method.getName match
        case "getConnection" =>
          onGetConnection()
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
            val sqlArray = newSqlArray()
            val _ = arrayElements.synchronized(arrayElements.put(sqlArray, values))
            sqlArray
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
            onRollback()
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
      val boundParams = scala.collection.mutable.HashMap.empty[Int, BoundParam]
      def checkBindings(): Unit =
        val expected = (1 to expectedPlaceholders).toSet
        if boundParams.keySet.toSet != expected then
          throw AssertionError(
            s"Placeholder mismatch for SQL [$sql]: expected indices $expected, got ${boundParams.keySet.toSet}."
          )
        val _ = bindingLog.add((sql, boundParams.toMap))

      def recordIndex(idx: Int, param: BoundParam): Unit =
        if idx < 1 || idx > expectedPlaceholders then
          throw AssertionError(s"Parameter index $idx out of bounds (1..$expectedPlaceholders) for SQL [$sql].")
        boundParams.update(idx, param)

      proxy(classOf[PreparedStatement]) { (method, args) =>
        method.getName match
          case "setString" | "setInt" | "setDouble" | "setObject" =>
            recordIndex(args(0).asInstanceOf[Int], BoundParam.Value(args(1)))
            null
          case "setBytes" =>
            recordIndex(args(0).asInstanceOf[Int], BoundParam.Bytes(args(1).asInstanceOf[Array[Byte]].toVector))
            null
          case "setNull" =>
            recordIndex(args(0).asInstanceOf[Int], BoundParam.Null(args(1).asInstanceOf[Int]))
            null
          case "setArray" =>
            val sqlArray = args(1).asInstanceOf[SqlArray]
            val values = arrayElements.synchronized(Option(arrayElements.get(sqlArray)).getOrElse(Vector.empty))
            recordIndex(args(0).asInstanceOf[Int], BoundParam.ArrayParam(values))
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
            failStatementCancel.foreach(throw _)
            null
          case "close" =>
            onStatementClose()
            failStatementClose.foreach(throw _)
            null
          case other => throw UnsupportedOperationException(other)
      }

    private def newSqlArray(): SqlArray =
      proxy(classOf[SqlArray]) { (method, _) =>
        method.getName match
          case "free" =>
            arraysFreed.incrementAndGet()
            failArrayFree.foreach(throw _)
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
            resultSetNextCalls.incrementAndGet()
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
