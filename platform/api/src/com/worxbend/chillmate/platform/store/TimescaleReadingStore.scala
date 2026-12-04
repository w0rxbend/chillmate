package com.worxbend.chillmate.platform.store

import com.worxbend.chillmate.platform.domain.DeletePolicy
import com.worxbend.chillmate.platform.domain.DeleteResult
import com.worxbend.chillmate.platform.domain.Families
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubInsertError
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdSource
import com.worxbend.chillmate.platform.domain.IdempotencyClaim
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.PageCursor
import com.worxbend.chillmate.platform.domain.RequestFingerprint
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.SampleRecord
import com.worxbend.chillmate.platform.domain.ScrapeCommit
import com.worxbend.chillmate.platform.domain.ScrapeKey
import com.worxbend.chillmate.platform.domain.ScrapePlan
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.ScrapeRow
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SensorRecord
import com.worxbend.chillmate.platform.domain.StoredKey

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import scala.util.control.NonFatal
import wvlet.uni.control.Control
import wvlet.uni.control.Fiber

final class TimescaleReadingStore(dataSource: DataSource, ids: IdSource) extends ReadingStore:
  def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[HubInsertError, HubRecord] =
    transaction { connection =>
      try
        update(connection, SqlText.insertHub) { statement =>
          statement.setString(1, hub.id.value)
          statement.setString(2, hub.metricsUrl)
          setInstant(statement, 3, hub.createTime)
          setInstant(statement, 4, hub.updateTime)
        }
        record.foreach(write => saveKey(connection, write(hub)))
        Right(hub)
      catch case error: SQLException if error.getSQLState == TimescaleReadingStore.UniqueViolation =>
        Left(HubInsertError.AlreadyExists)
    }

  def findHub(id: HubId): Option[HubRecord] =
    transaction(connection => findHubOn(connection, id))

  def listHubs(after: Option[HubId], limit: Int): Vector[HubRecord] =
    queryAll(
      SqlText.listHubs,
      statement =>
        setFlag(statement, 1, after)
        setOptionalString(statement, 2, after.map(_.value))
        statement.setInt(3, limit)
      ,
      readHub,
    )

  def updateMetricsUrl(id: HubId, metricsUrl: String, updateTime: Instant): Option[HubRecord] =
    transaction { connection =>
      val changed = update(connection, SqlText.updateMetricsUrl) { statement =>
        statement.setString(1, metricsUrl)
        setInstant(statement, 2, updateTime)
        statement.setString(3, id.value)
      }
      if changed == 0 then None else findHubOn(connection, id)
    }

  def deleteHub(id: HubId, policy: DeletePolicy): DeleteResult =
    transaction { connection =>
      if findHubOn(connection, id).isEmpty then DeleteResult.Missing
      else if policy == DeletePolicy.KeepChildren && hasChildren(connection, id) then DeleteResult.Blocked
      else
        update(connection, SqlText.deleteHub)(_.setString(1, id.value))
        DeleteResult.Deleted
    }

  def findSensor(hubId: HubId, sensorId: SensorId): Option[SensorRecord] =
    queryOne(
      SqlText.findSensor,
      statement =>
        statement.setString(1, hubId.value)
        statement.setString(2, sensorId.value)
      ,
      readSensor,
    )

  def listSensors(hubId: HubId, after: Option[SensorId], limit: Int): Vector[SensorRecord] =
    queryAll(
      SqlText.listSensors,
      statement =>
        statement.setString(1, hubId.value)
        setFlag(statement, 2, after)
        setOptionalString(statement, 3, after.map(_.value))
        statement.setInt(4, limit)
      ,
      readSensor,
    )

  def latestSamples(hubId: HubId, sensorId: SensorId): Vector[SampleRecord] =
    val rows = queryAll(SqlText.latestSamples, bindSensor(hubId, sensorId), readSample(hubId, sensorId))
    rows.sortBy(sample => Families.rank(sample.metric))

  def findSample(hubId: HubId, sensorId: SensorId, sampleId: ResourceId): Option[SampleRecord] =
    queryOne(
      SqlText.findSample,
      statement =>
        bindSensor(hubId, sensorId)(statement)
        statement.setString(3, sampleId.value)
      ,
      readSample(hubId, sensorId),
    )

  def listSamples(query: SampleQuery): Vector[SampleRecord] =
    val window = query.window
    val after = query.after
    queryAll(
      SqlText.listSamples,
      statement =>
        bindSensor(query.hubId, query.sensorId)(statement)
        setFlag(statement, 3, window.metric)
        setOptionalString(statement, 4, window.metric)
        setFlag(statement, 5, window.start)
        setOptionalInstant(statement, 6, window.start)
        setFlag(statement, 7, window.end)
        setOptionalInstant(statement, 8, window.end)
        setFlag(statement, 9, after)
        setOptionalInstant(statement, 10, after.map(_.observedAt))
        setOptionalString(statement, 11, after.map(_.metric))
        setOptionalString(statement, 12, after.map(_.sampleId.value))
        statement.setInt(13, query.limit)
      ,
      readSample(query.hubId, query.sensorId),
    )

  def findScrape(hubId: HubId, scrapeId: ResourceId): Option[ScrapeRecord] =
    queryOne(
      SqlText.findScrape,
      statement =>
        statement.setString(1, hubId.value)
        statement.setString(2, scrapeId.value)
      ,
      readScrape,
    )

  def listScrapes(hubId: HubId, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord] =
    queryAll(
      SqlText.listScrapes,
      statement =>
        statement.setString(1, hubId.value)
        setFlag(statement, 2, after)
        setOptionalInstant(statement, 3, after.map(_.startedAt))
        setOptionalString(statement, 4, after.map(_.scrapeId.value))
        statement.setInt(5, limit)
      ,
      readScrape,
    )

  def commitScrape(commit: ScrapeCommit, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeRecord =
    transaction { connection =>
      val plan = ScrapePlan.of(commit, sensorsOn(connection, commit.hubId), ids)
      plan.newSensors.foreach(insertSensor(connection, _))
      plan.samples.foreach(insertSample(connection, _))
      insertScrape(connection, plan.record)
      record.foreach(write => saveKey(connection, write(plan.record)))
      plan.record
    }

  def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim =
    transaction { connection =>
      update(connection, SqlText.purgeKeys) { statement =>
        setInstant(statement, 1, request.receivedAt.minus(IdempotencyRequest.Retention))
      }
      loadKey(connection, request.key) match
        case Some(stored) => stored.claimFor(request.fingerprint)
        case None =>
          insertKey(connection, request)
          IdempotencyClaim.Proceed
    }

  def completeIdempotency(write: IdempotencyWrite): Unit =
    transaction(connection => saveKey(connection, write))

  def abandonIdempotency(key: String): Unit =
    transaction(connection => update(connection, SqlText.abandonKey)(_.setString(1, key)))

  def putCursor(token: String, cursor: PageCursor, createdAt: Instant): Unit =
    transaction { connection =>
      update(connection, SqlText.insertCursor) { statement =>
        statement.setString(1, token)
        statement.setString(2, cursor.listName)
        statement.setString(3, cursor.fingerprint)
        statement.setString(4, cursor.sortKey)
        setInstant(statement, 5, createdAt)
      }
    }

  def findCursor(token: String): Option[PageCursor] =
    queryOne(
      SqlText.findCursor,
      _.setString(1, token),
      result => PageCursor(result.getString(1), result.getString(2), result.getString(3)),
    )

  private def transaction[A](body: Connection => A): A =
    Control.withResource(dataSource.getConnection()) { connection =>
      // Cancel runs on another thread. A close failure there must not replace the query error.
      Fiber.onCancel(() => release(connection))
      try
        connection.setAutoCommit(false)
        val saved = body(connection)
        connection.commit()
        saved
      catch
        case NonFatal(error) =>
          rollback(connection, error)
          throw error
    }

  private def rollback(connection: Connection, error: Throwable): Unit =
    try connection.rollback()
    catch case NonFatal(cleanup) => error.addSuppressed(cleanup)

  private def release(connection: Connection): Unit =
    try connection.close()
    catch case NonFatal(_) => () // The query error, if any, is reported by the thread that ran the query.

  private def queryAll[A](sql: String, bind: PreparedStatement => Unit, read: ResultSet => A): Vector[A] =
    transaction(connection => selectAll(connection, sql, bind, read))

  private def queryOne[A](sql: String, bind: PreparedStatement => Unit, read: ResultSet => A): Option[A] =
    queryAll(sql, bind, read).headOption

  private def selectAll[A](
      connection: Connection,
      sql: String,
      bind: PreparedStatement => Unit,
      read: ResultSet => A,
  ): Vector[A] =
    val statement = connection.prepareStatement(sql)
    try
      bind(statement)
      val result = statement.executeQuery()
      try
        val rows = Vector.newBuilder[A]
        while result.next() do rows += read(result)
        rows.result()
      finally result.close()
    finally statement.close()

  private def update(connection: Connection, sql: String)(bind: PreparedStatement => Unit): Int =
    val statement = connection.prepareStatement(sql)
    try
      bind(statement)
      statement.executeUpdate()
    finally statement.close()

  private def findHubOn(connection: Connection, id: HubId): Option[HubRecord] =
    selectAll(connection, SqlText.findHub, _.setString(1, id.value), readHub).headOption

  private def hasChildren(connection: Connection, id: HubId): Boolean =
    val bind = (statement: PreparedStatement) =>
      statement.setString(1, id.value)
      statement.setString(2, id.value)
      statement.setString(3, id.value)
    selectAll(connection, SqlText.hasChildren, bind, _.getBoolean(1)).headOption.contains(true)

  private def sensorsOn(connection: Connection, hubId: HubId): Vector[SensorRecord] =
    selectAll(connection, SqlText.sensorsOfHub, _.setString(1, hubId.value), readSensor)

  private def insertSensor(connection: Connection, sensor: SensorRecord): Unit =
    update(connection, SqlText.insertSensor) { statement =>
      statement.setString(1, sensor.hubId.value)
      statement.setString(2, sensor.sensorId.value)
      statement.setString(3, sensor.displayName)
      statement.setString(4, sensor.mac)
    }

  private def insertSample(connection: Connection, sample: SampleRecord): Unit =
    update(connection, SqlText.insertSample) { statement =>
      setInstant(statement, 1, sample.observedAt)
      statement.setString(2, sample.hubId.value)
      statement.setString(3, sample.sensorId.value)
      statement.setString(4, sample.sampleId.value)
      statement.setString(5, sample.metric)
      statement.setDouble(6, sample.value)
      statement.setString(7, sample.scrapeId.value)
    }

  private def insertScrape(connection: Connection, scrape: ScrapeRecord): Unit =
    val row = ScrapeRow.of(scrape.outcome)
    update(connection, SqlText.insertScrape) { statement =>
      setInstant(statement, 1, scrape.startedAt)
      statement.setString(2, scrape.hubId.value)
      statement.setString(3, scrape.scrapeId.value)
      statement.setString(4, row.state)
      setInstant(statement, 5, scrape.finishedAt)
      statement.setString(6, scrape.metricsUrl)
      setOptionalInt(statement, 7, row.httpStatus)
      statement.setInt(8, row.sensorCount)
      statement.setInt(9, row.sampleCount)
      setOptionalString(statement, 10, row.errorCode)
      setOptionalString(statement, 11, row.errorDetail)
    }

  private def insertKey(connection: Connection, request: IdempotencyRequest): Unit =
    val fingerprint = request.fingerprint
    update(connection, SqlText.insertKey) { statement =>
      statement.setString(1, request.key)
      statement.setString(2, fingerprint.method)
      statement.setString(3, fingerprint.path)
      statement.setString(4, fingerprint.rawQuery)
      statement.setBytes(5, fingerprint.bodySha256)
      setInstant(statement, 6, request.receivedAt)
    }

  private def saveKey(connection: Connection, write: IdempotencyWrite): Unit =
    update(connection, SqlText.completeKey) { statement =>
      statement.setInt(1, write.status)
      setOptionalString(statement, 2, write.contentType)
      statement.setBytes(3, write.body)
      statement.setString(4, write.key)
    }

  private def loadKey(connection: Connection, key: String): Option[StoredKey] =
    selectAll(connection, SqlText.findKey, _.setString(1, key), readKey).headOption

  private def readKey(result: ResultSet): StoredKey =
    val fingerprint =
      RequestFingerprint(result.getString(1), result.getString(2), result.getString(3), result.getBytes(4))
    StoredKey(fingerprint, optionalInt(result, 5), optionalString(result, 6), Option(result.getBytes(7)))

  private def readHub(result: ResultSet): HubRecord =
    HubRecord(HubId.trusted(result.getString(1)), result.getString(2), instant(result, 3), instant(result, 4))

  private def readSensor(result: ResultSet): SensorRecord =
    SensorRecord(
      HubId.trusted(result.getString(1)),
      SensorId.trusted(result.getString(2)),
      result.getString(3),
      result.getString(4),
    )

  private def readSample(hubId: HubId, sensorId: SensorId)(result: ResultSet): SampleRecord =
    SampleRecord(
      hubId,
      sensorId,
      ResourceId.trusted(result.getString(2)),
      result.getString(3),
      result.getDouble(4),
      instant(result, 1),
      ResourceId.trusted(result.getString(5)),
    )

  private def readScrape(result: ResultSet): ScrapeRecord =
    val scrapeId = result.getString(3)
    val row = ScrapeRow(
      result.getString(4),
      optionalInt(result, 7),
      result.getInt(8),
      result.getInt(9),
      optionalString(result, 10),
      optionalString(result, 11),
    )
    val outcome = row.outcome.getOrElse(throw IllegalStateException(s"Stored scrape $scrapeId has an unknown state."))
    ScrapeRecord(
      HubId.trusted(result.getString(2)),
      ResourceId.trusted(scrapeId),
      instant(result, 1),
      instant(result, 5),
      result.getString(6),
      outcome,
    )

  private def bindSensor(hubId: HubId, sensorId: SensorId)(statement: PreparedStatement): Unit =
    statement.setString(1, hubId.value)
    statement.setString(2, sensorId.value)

  private def instant(result: ResultSet, index: Int): Instant =
    result.getObject(index, classOf[OffsetDateTime]).toInstant

  private def optionalString(result: ResultSet, index: Int): Option[String] =
    Option(result.getString(index))

  private def optionalInt(result: ResultSet, index: Int): Option[Int] =
    val number = result.getInt(index)
    if result.wasNull() then None else Some(number)

  private def setInstant(statement: PreparedStatement, index: Int, instant: Instant): Unit =
    statement.setObject(index, OffsetDateTime.ofInstant(instant, ZoneOffset.UTC))

  private def setOptionalInstant(statement: PreparedStatement, index: Int, instant: Option[Instant]): Unit =
    instant match
      case Some(value) => setInstant(statement, index, value)
      case None        => statement.setNull(index, Types.TIMESTAMP_WITH_TIMEZONE)

  private def setOptionalString(statement: PreparedStatement, index: Int, value: Option[String]): Unit =
    value match
      case Some(text) => statement.setString(index, text)
      case None       => statement.setNull(index, Types.VARCHAR)

  private def setOptionalInt(statement: PreparedStatement, index: Int, value: Option[Int]): Unit =
    value match
      case Some(number) => statement.setInt(index, number)
      case None         => statement.setNull(index, Types.INTEGER)

  private def setFlag[A](statement: PreparedStatement, index: Int, value: Option[A]): Unit =
    value match
      case Some(_) => statement.setString(index, "1")
      case None    => statement.setNull(index, Types.VARCHAR)
end TimescaleReadingStore

object TimescaleReadingStore:
  /** PostgreSQL SQLSTATE for a unique key violation. */
  val UniqueViolation: String = "23505"
