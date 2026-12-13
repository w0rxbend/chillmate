package com.worxbend.chillmate.platform.store

import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.PageCursor
import com.worxbend.chillmate.platform.domain.RequestFingerprint
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.SampleRecord
import com.worxbend.chillmate.platform.domain.ScrapeKey
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.ScrapeRow
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SensorRecord
import com.worxbend.chillmate.platform.domain.StoredKey

import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** PreparedStatement parameter binders and ResultSet row mappers for TimescaleReadingStore. */
private[store] object StoreCodecs:
  def readHub(rows: ResultSet): HubRecord =
    HubRecord(HubId.trusted(rows.getString(1)), rows.getString(2), instant(rows, 3), instant(rows, 4))

  def readSensor(rows: ResultSet): SensorRecord =
    SensorRecord(
      HubId.trusted(rows.getString(1)),
      SensorId.trusted(rows.getString(2)),
      rows.getString(3),
      rows.getString(4),
    )

  def readSample(hubId: HubId, sensorId: SensorId)(rows: ResultSet): SampleRecord =
    SampleRecord(
      hubId,
      sensorId,
      ResourceId.trusted(rows.getString(2)),
      rows.getString(3),
      rows.getDouble(4),
      instant(rows, 1),
      ResourceId.trusted(rows.getString(5)),
    )

  def readSampleForHub(hubId: HubId)(rows: ResultSet): SampleRecord =
    readSample(hubId, SensorId.trusted(rows.getString(6)))(rows)

  def readScrape(rows: ResultSet): ScrapeRecord =
    val scrapeId = rows.getString(3)
    val row = ScrapeRow(
      rows.getString(4),
      optionalInt(rows, 7),
      rows.getInt(8),
      rows.getInt(9),
      optionalString(rows, 10),
      optionalString(rows, 11),
    )
    val outcome = row.outcome.getOrElse(throw IllegalStateException(s"Stored scrape $scrapeId has an unknown state."))
    ScrapeRecord(
      HubId.trusted(rows.getString(2)),
      ResourceId.trusted(scrapeId),
      instant(rows, 1),
      instant(rows, 5),
      rows.getString(6),
      outcome,
    )

  def readKey(rows: ResultSet): StoredKey =
    val fingerprint =
      RequestFingerprint(rows.getString(1), rows.getString(2), rows.getString(3), rows.getBytes(4))
    StoredKey(fingerprint, optionalInt(rows, 5), optionalString(rows, 6), Option(rows.getBytes(7)))

  def readCursor(rows: ResultSet): PageCursor =
    PageCursor(rows.getString(1), rows.getString(2), rows.getString(3))

  def bindSensor(hubId: HubId, sensorId: SensorId)(statement: PreparedStatement): Unit =
    statement.setString(1, hubId.value)
    statement.setString(2, sensorId.value)

  def bindInsertHub(hub: HubRecord)(statement: PreparedStatement): Unit =
    statement.setString(1, hub.id.value)
    statement.setString(2, hub.metricsUrl)
    setInstant(statement, 3, hub.createTime)
    setInstant(statement, 4, hub.updateTime)

  def bindInsertSensor(sensor: SensorRecord)(statement: PreparedStatement): Unit =
    statement.setString(1, sensor.hubId.value)
    statement.setString(2, sensor.sensorId.value)
    statement.setString(3, sensor.displayName)
    statement.setString(4, sensor.mac)

  def bindInsertSample(sample: SampleRecord)(statement: PreparedStatement): Unit =
    setInstant(statement, 1, sample.observedAt)
    statement.setString(2, sample.hubId.value)
    statement.setString(3, sample.sensorId.value)
    statement.setString(4, sample.sampleId.value)
    statement.setString(5, sample.metric)
    statement.setDouble(6, sample.value)
    statement.setString(7, sample.scrapeId.value)

  def bindInsertScrape(scrape: ScrapeRecord)(statement: PreparedStatement): Unit =
    val row = ScrapeRow.of(scrape.outcome)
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

  def bindListSamples(query: SampleQuery)(statement: PreparedStatement): Unit =
    val window = query.window
    val after = query.after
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

  def bindListScrapes(hubId: HubId, after: Option[ScrapeKey], limit: Int)(statement: PreparedStatement): Unit =
    statement.setString(1, hubId.value)
    setFlag(statement, 2, after)
    setOptionalInstant(statement, 3, after.map(_.startedAt))
    setOptionalString(statement, 4, after.map(_.scrapeId.value))
    statement.setInt(5, limit)

  def bindInsertKey(request: IdempotencyRequest)(statement: PreparedStatement): Unit =
    val fingerprint = request.fingerprint
    statement.setString(1, request.key)
    statement.setString(2, fingerprint.method)
    statement.setString(3, fingerprint.path)
    statement.setString(4, fingerprint.rawQuery)
    statement.setBytes(5, fingerprint.bodySha256)
    setInstant(statement, 6, request.receivedAt)

  def bindCompleteKey(write: IdempotencyWrite)(statement: PreparedStatement): Unit =
    statement.setInt(1, write.status)
    setOptionalString(statement, 2, write.contentType)
    statement.setBytes(3, write.body)
    statement.setString(4, write.key)

  def bindInsertCursor(token: String, cursor: PageCursor, createdAt: Instant)(statement: PreparedStatement): Unit =
    statement.setString(1, token)
    statement.setString(2, cursor.listName)
    statement.setString(3, cursor.fingerprint)
    statement.setString(4, cursor.sortKey)
    setInstant(statement, 5, createdAt)

  def setInstant(statement: PreparedStatement, index: Int, value: Instant): Unit =
    statement.setObject(index, OffsetDateTime.ofInstant(value, ZoneOffset.UTC))

  def setOptionalInstant(statement: PreparedStatement, index: Int, value: Option[Instant]): Unit =
    value match
      case Some(instant) => setInstant(statement, index, instant)
      case None          => statement.setNull(index, Types.TIMESTAMP_WITH_TIMEZONE)

  def setOptionalString(statement: PreparedStatement, index: Int, value: Option[String]): Unit =
    value match
      case Some(text) => statement.setString(index, text)
      case None       => statement.setNull(index, Types.VARCHAR)

  def setOptionalInt(statement: PreparedStatement, index: Int, value: Option[Int]): Unit =
    value match
      case Some(number) => statement.setInt(index, number)
      case None         => statement.setNull(index, Types.INTEGER)

  def setFlag[A](statement: PreparedStatement, index: Int, value: Option[A]): Unit =
    value match
      case Some(_) => statement.setString(index, "1")
      case None    => statement.setNull(index, Types.VARCHAR)

  private def instant(rows: ResultSet, index: Int): Instant =
    rows.getObject(index, classOf[OffsetDateTime]).toInstant

  private def optionalString(rows: ResultSet, index: Int): Option[String] =
    Option(rows.getString(index))

  private def optionalInt(rows: ResultSet, index: Int): Option[Int] =
    val number = rows.getInt(index)
    if rows.wasNull() then None else Some(number)
