package chillmate.platform.store

import chillmate.platform.domain.*

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Arrays
import javax.sql.DataSource
import scala.util.control.NonFatal
import wvlet.uni.control.Control
import wvlet.uni.control.Fiber

final class TimescaleReadingStore(dataSource: DataSource, ids: IdSource) extends ReadingStore:
  def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[String, HubRecord] =
    transaction { connection =>
      val statement = connection.prepareStatement(SqlText.insertHub)
      try
        statement.setString(1, hub.id)
        statement.setString(2, hub.metricsUrl)
        setInstant(statement, 3, hub.createTime)
        setInstant(statement, 4, hub.updateTime)
        statement.executeUpdate()
        record.foreach(write => saveKey(connection, write(hub)))
        Right(hub)
      catch case error: SQLException if error.getSQLState == "23505" => Left("exists")
      finally statement.close()
    }

  def findHub(id: String): Option[HubRecord] =
    queryOne(
      "SELECT hub_id, metrics_url, create_time, update_time FROM hub WHERE hub_id = ?",
      _.setString(1, id),
      readHub
    )

  def listHubs(after: Option[String], limit: Int): Vector[HubRecord] =
    queryAll(
      """SELECT hub_id, metrics_url, create_time, update_time
        |FROM hub
        |WHERE (? IS NULL OR hub_id > ?)
        |ORDER BY hub_id
        |LIMIT ?""".stripMargin,
      statement =>
        setFlag(statement, 1, after)
        setOptionalString(statement, 2, after)
        statement.setInt(3, limit)
      ,
      readHub
    )

  def updateMetricsUrl(id: String, metricsUrl: String, updateTime: Instant): Option[HubRecord] =
    transaction { connection =>
      val statement = connection.prepareStatement(
        "UPDATE hub SET metrics_url = ?, update_time = ? WHERE hub_id = ?"
      )
      try
        statement.setString(1, metricsUrl)
        setInstant(statement, 2, updateTime)
        statement.setString(3, id)
        if statement.executeUpdate() == 0 then None
        else findHubOn(connection, id)
      finally statement.close()
    }

  def deleteHub(id: String, force: Boolean): DeleteResult =
    transaction { connection =>
      if findHubOn(connection, id).isEmpty then DeleteResult.Missing
      else if !force && children(connection, id) then DeleteResult.Blocked
      else
        val statement = connection.prepareStatement("DELETE FROM hub WHERE hub_id = ?")
        try
          statement.setString(1, id)
          statement.executeUpdate()
          DeleteResult.Deleted
        finally statement.close()
    }

  def findSensor(hubId: String, sensorId: String): Option[SensorRecord] =
    queryOne(
      """SELECT hub_id, sensor_id, display_name, mac
        |FROM sensor WHERE hub_id = ? AND sensor_id = ?""".stripMargin,
      statement =>
        statement.setString(1, hubId)
        statement.setString(2, sensorId)
      ,
      readSensor
    )

  def listSensors(hubId: String, after: Option[String], limit: Int): Vector[SensorRecord] =
    queryAll(
      """SELECT hub_id, sensor_id, display_name, mac
        |FROM sensor
        |WHERE hub_id = ?
        |  AND (? IS NULL OR sensor_id > ?)
        |ORDER BY sensor_id
        |LIMIT ?""".stripMargin,
      statement =>
        statement.setString(1, hubId)
        setFlag(statement, 2, after)
        setOptionalString(statement, 3, after)
        statement.setInt(4, limit)
      ,
      readSensor
    )

  def latestSamples(hubId: String, sensorId: String): Vector[SampleRecord] =
    val rows = queryAll(
      SqlText.latestSamples,
      statement =>
        statement.setString(1, hubId)
        statement.setString(2, sensorId)
      ,
      readSample(hubId, sensorId)
    )
    rows.sortBy(sample => Families.rank(sample.metric))

  def findSample(hubId: String, sensorId: String, sampleId: String): Option[SampleRecord] =
    queryOne(
      """SELECT observed_at, sample_id, metric, value, scrape_id
        |FROM sample
        |WHERE hub_id = ? AND sensor_id = ? AND sample_id = ?
        |LIMIT 1""".stripMargin,
      statement =>
        statement.setString(1, hubId)
        statement.setString(2, sensorId)
        statement.setString(3, sampleId)
      ,
      readSample(hubId, sensorId)
    )

  def listSamples(
      hubId: String,
      sensorId: String,
      metric: Option[String],
      start: Option[Instant],
      end: Option[Instant],
      after: Option[SampleKey],
      limit: Int
  ): Vector[SampleRecord] =
    queryAll(
      SqlText.listSamples,
      statement =>
        statement.setString(1, hubId)
        statement.setString(2, sensorId)
        setFlag(statement, 3, metric)
        setOptionalString(statement, 4, metric)
        setFlag(statement, 5, start)
        setOptionalInstant(statement, 6, start)
        setFlag(statement, 7, end)
        setOptionalInstant(statement, 8, end)
        setFlag(statement, 9, after)
        setOptionalInstant(statement, 10, after.map(_.observedAt))
        setOptionalString(statement, 11, after.map(_.metric))
        setOptionalString(statement, 12, after.map(_.sampleId))
        statement.setInt(13, limit)
      ,
      readSample(hubId, sensorId)
    )

  def findScrape(hubId: String, scrapeId: String): Option[ScrapeRecord] =
    queryOne(
      """SELECT started_at, hub_id, scrape_id, state, finished_at, metrics_url,
        |       http_status, sensor_count, sample_count, error_code, error_detail
        |FROM scrape
        |WHERE hub_id = ? AND scrape_id = ?
        |LIMIT 1""".stripMargin,
      statement =>
        statement.setString(1, hubId)
        statement.setString(2, scrapeId)
      ,
      readScrape
    )

  def listScrapes(hubId: String, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord] =
    queryAll(
      """SELECT started_at, hub_id, scrape_id, state, finished_at, metrics_url,
        |       http_status, sensor_count, sample_count, error_code, error_detail
        |FROM scrape
        |WHERE hub_id = ?
        |  AND (? IS NULL OR (started_at, scrape_id) < (?, ?))
        |ORDER BY started_at DESC, scrape_id DESC
        |LIMIT ?""".stripMargin,
      statement =>
        statement.setString(1, hubId)
        setFlag(statement, 2, after)
        setOptionalInstant(statement, 3, after.map(_.startedAt))
        setOptionalString(statement, 4, after.map(_.scrapeId))
        statement.setInt(5, limit)
      ,
      readScrape
    )

  def commitScrape(
      hubId: String,
      scrapeId: String,
      startedAt: Instant,
      finishedAt: Instant,
      metricsUrl: String,
      httpStatus: Option[Int],
      observedAt: Instant,
      gauges: Option[Vector[GaugeSample]],
      failure: Option[String],
      record: Option[ScrapeRecord => IdempotencyWrite]
  ): ScrapeRecord =
    transaction { connection =>
      val stored = gauges match
        case None =>
          failureRow(hubId, scrapeId, startedAt, finishedAt, metricsUrl, httpStatus, failure)
        case Some(rows) =>
          val existing = sensorsOn(connection, hubId)
          SensorPlan.assign(hubId, existing, rows, () => ids.sensorToken()) match
            case SensorPlan.Conflict =>
              failureRow(
                hubId,
                scrapeId,
                startedAt,
                finishedAt,
                metricsUrl,
                httpStatus,
                Some(ErrorCode.SensorConflict)
              )
            case SensorPlan.Ready(groups) =>
              groups.foreach { group =>
                if group.isNew then insertSensor(connection, group.sensor)
              }
              val count = groups.map { group =>
                group.gauges.foreach { gauge =>
                  insertSample(connection, hubId, group.sensor.sensorId, scrapeId, observedAt, gauge)
                }
                group.gauges.size
              }.sum
              ScrapeRecord(
                hubId,
                scrapeId,
                ScrapeState.Succeeded,
                startedAt,
                finishedAt,
                metricsUrl,
                httpStatus,
                groups.size,
                count,
                None,
                None
              )
      insertScrape(connection, stored)
      record.foreach(write => saveKey(connection, write(stored)))
      stored
    }

  def claimIdempotency(
      key: String,
      method: String,
      path: String,
      rawQuery: String,
      bodySha256: Array[Byte],
      receivedAt: Instant
  ): IdempotencyClaim =
    transaction { connection =>
      val purge = connection.prepareStatement("DELETE FROM idempotency_key WHERE received_at <= ?")
      try
        setInstant(purge, 1, receivedAt.minus(24, ChronoUnit.HOURS))
        purge.executeUpdate()
      finally purge.close()
      loadKey(connection, key) match
        case None =>
          val insert = connection.prepareStatement(
            """INSERT INTO idempotency_key (
              |  key_value, method, path, raw_query, body_sha256, http_status, content_type, response_body, received_at
              |) VALUES (?, ?, ?, ?, ?, NULL, NULL, NULL, ?)""".stripMargin
          )
          try
            insert.setString(1, key)
            insert.setString(2, method)
            insert.setString(3, path)
            insert.setString(4, rawQuery)
            insert.setBytes(5, bodySha256)
            setInstant(insert, 6, receivedAt)
            insert.executeUpdate()
            IdempotencyClaim.Proceed
          finally insert.close()
        case Some(row) if !sameRequest(row, method, path, rawQuery, bodySha256) =>
          IdempotencyClaim.Mismatch
        case Some(row) =>
          (row.status, row.body) match
            case (Some(status), Some(body)) => IdempotencyClaim.Replay(status, row.contentType, body)
            case _                           => IdempotencyClaim.InFlight
    }

  def completeIdempotency(write: IdempotencyWrite): Unit =
    transaction(connection => saveKey(connection, write))

  def abandonIdempotency(key: String): Unit =
    transaction { connection =>
      val statement = connection.prepareStatement(
        "DELETE FROM idempotency_key WHERE key_value = ? AND http_status IS NULL"
      )
      try
        statement.setString(1, key)
        statement.executeUpdate()
      finally statement.close()
    }

  def putCursor(token: String, listName: String, fingerprint: String, sortKey: String, createdAt: Instant): Unit =
    transaction { connection =>
      val statement = connection.prepareStatement(
        """INSERT INTO page_cursor (token, list_name, fingerprint, sort_key, created_at)
          |VALUES (?, ?, ?, ?, ?)""".stripMargin
      )
      try
        statement.setString(1, token)
        statement.setString(2, listName)
        statement.setString(3, fingerprint)
        statement.setString(4, sortKey)
        setInstant(statement, 5, createdAt)
        statement.executeUpdate()
      finally statement.close()
    }

  def findCursor(token: String): Option[(String, String, String)] =
    queryOne(
      "SELECT list_name, fingerprint, sort_key FROM page_cursor WHERE token = ?",
      _.setString(1, token),
      result => (result.getString(1), result.getString(2), result.getString(3))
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
          try connection.rollback()
          catch case NonFatal(_) => ()
          throw error
    }

  private def release(connection: Connection): Unit =
    try connection.close()
    catch case NonFatal(_) => ()

  private def queryAll[A](sql: String, bind: PreparedStatement => Unit, read: ResultSet => A): Vector[A] =
    transaction { connection =>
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
    }

  private def queryOne[A](sql: String, bind: PreparedStatement => Unit, read: ResultSet => A): Option[A] =
    queryAll(sql, bind, read).headOption

  private def findHubOn(connection: Connection, id: String): Option[HubRecord] =
    val statement = connection.prepareStatement(
      "SELECT hub_id, metrics_url, create_time, update_time FROM hub WHERE hub_id = ?"
    )
    try
      statement.setString(1, id)
      val result = statement.executeQuery()
      try if result.next() then Some(readHub(result)) else None
      finally result.close()
    finally statement.close()

  private def children(connection: Connection, id: String): Boolean =
    val statement = connection.prepareStatement(
      """SELECT
        |  EXISTS (SELECT 1 FROM sensor WHERE hub_id = ?)
        |  OR EXISTS (SELECT 1 FROM sample WHERE hub_id = ?)
        |  OR EXISTS (SELECT 1 FROM scrape WHERE hub_id = ?)""".stripMargin
    )
    try
      statement.setString(1, id)
      statement.setString(2, id)
      statement.setString(3, id)
      val result = statement.executeQuery()
      try result.next() && result.getBoolean(1)
      finally result.close()
    finally statement.close()

  private def sensorsOn(connection: Connection, hubId: String): Vector[SensorRecord] =
    val statement = connection.prepareStatement(
      "SELECT hub_id, sensor_id, display_name, mac FROM sensor WHERE hub_id = ?"
    )
    try
      statement.setString(1, hubId)
      val result = statement.executeQuery()
      try
        val rows = Vector.newBuilder[SensorRecord]
        while result.next() do rows += readSensor(result)
        rows.result()
      finally result.close()
    finally statement.close()

  private def insertSensor(connection: Connection, sensor: SensorRecord): Unit =
    val statement = connection.prepareStatement(SqlText.insertSensor)
    try
      statement.setString(1, sensor.hubId)
      statement.setString(2, sensor.sensorId)
      statement.setString(3, sensor.displayName)
      statement.setString(4, sensor.mac)
      statement.executeUpdate()
    finally statement.close()

  private def insertSample(
      connection: Connection,
      hubId: String,
      sensorId: String,
      scrapeId: String,
      observedAt: Instant,
      gauge: GaugeSample
  ): Unit =
    val statement = connection.prepareStatement(SqlText.insertSample)
    try
      setInstant(statement, 1, observedAt)
      statement.setString(2, hubId)
      statement.setString(3, sensorId)
      statement.setString(4, ids.resourceId())
      statement.setString(5, gauge.metric)
      statement.setDouble(6, gauge.value)
      statement.setString(7, scrapeId)
      statement.executeUpdate()
    finally statement.close()

  private def insertScrape(connection: Connection, scrape: ScrapeRecord): Unit =
    val statement = connection.prepareStatement(SqlText.insertScrape)
    try
      setInstant(statement, 1, scrape.startedAt)
      statement.setString(2, scrape.hubId)
      statement.setString(3, scrape.scrapeId)
      statement.setString(4, scrape.state)
      setInstant(statement, 5, scrape.finishedAt)
      statement.setString(6, scrape.metricsUrl)
      setOptionalInt(statement, 7, scrape.httpStatus)
      statement.setInt(8, scrape.sensorCount)
      statement.setInt(9, scrape.sampleCount)
      setOptionalString(statement, 10, scrape.errorCode)
      setOptionalString(statement, 11, scrape.errorDetail)
      statement.executeUpdate()
    finally statement.close()

  private def saveKey(connection: Connection, write: IdempotencyWrite): Unit =
    val statement = connection.prepareStatement(
      "UPDATE idempotency_key SET http_status = ?, content_type = ?, response_body = ? WHERE key_value = ?"
    )
    try
      statement.setInt(1, write.status)
      setOptionalString(statement, 2, write.contentType)
      statement.setBytes(3, write.body)
      statement.setString(4, write.key)
      statement.executeUpdate()
    finally statement.close()

  private def loadKey(connection: Connection, key: String): Option[KeyRow] =
    val statement = connection.prepareStatement(
      """SELECT method, path, raw_query, body_sha256, http_status, content_type, response_body, received_at
        |FROM idempotency_key WHERE key_value = ?""".stripMargin
    )
    try
      statement.setString(1, key)
      val result = statement.executeQuery()
      try
        if result.next() then
          val status = result.getInt(5)
          val http = if result.wasNull() then None else Some(status)
          Some(
            KeyRow(
              result.getString(1),
              result.getString(2),
              result.getString(3),
              result.getBytes(4),
              http,
              optionalString(result, 6),
              Option(result.getBytes(7)),
              result.getObject(8, classOf[OffsetDateTime]).toInstant
            )
          )
        else None
      finally result.close()
    finally statement.close()

  private def sameRequest(row: KeyRow, method: String, path: String, rawQuery: String, hash: Array[Byte]): Boolean =
    row.method == method && row.path == path && row.rawQuery == rawQuery && Arrays.equals(row.hash, hash)

  private def failureRow(
      hubId: String,
      scrapeId: String,
      startedAt: Instant,
      finishedAt: Instant,
      metricsUrl: String,
      httpStatus: Option[Int],
      code: Option[String]
  ): ScrapeRecord =
    val error = code.getOrElse(ErrorCode.ExpositionInvalid)
    ScrapeRecord(
      hubId,
      scrapeId,
      ScrapeState.Failed,
      startedAt,
      finishedAt,
      metricsUrl,
      httpStatus,
      0,
      0,
      Some(error),
      Some(ErrorCode.detail(error))
    )

  private def readHub(result: ResultSet): HubRecord =
    HubRecord(result.getString(1), result.getString(2), instant(result, 3), instant(result, 4))

  private def readSensor(result: ResultSet): SensorRecord =
    SensorRecord(result.getString(1), result.getString(2), result.getString(3), result.getString(4))

  private def readSample(hubId: String, sensorId: String)(result: ResultSet): SampleRecord =
    SampleRecord(
      hubId,
      sensorId,
      result.getString(2),
      result.getString(3),
      result.getDouble(4),
      instant(result, 1),
      result.getString(5)
    )

  private def readScrape(result: ResultSet): ScrapeRecord =
    val status = result.getInt(7)
    val httpStatus = if result.wasNull() then None else Some(status)
    ScrapeRecord(
      result.getString(2),
      result.getString(3),
      result.getString(4),
      instant(result, 1),
      instant(result, 5),
      result.getString(6),
      httpStatus,
      result.getInt(8),
      result.getInt(9),
      optionalString(result, 10),
      optionalString(result, 11)
    )

  private def instant(result: ResultSet, index: Int): Instant =
    result.getObject(index, classOf[OffsetDateTime]).toInstant

  private def optionalString(result: ResultSet, index: Int): Option[String] =
    Option(result.getString(index))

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

  private final case class KeyRow(
      method: String,
      path: String,
      rawQuery: String,
      hash: Array[Byte],
      status: Option[Int],
      contentType: Option[String],
      body: Option[Array[Byte]],
      receivedAt: Instant
  )
end TimescaleReadingStore
