package com.worxbend.chillmate.platform.store

import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.MetricsUrl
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

import java.sql.Array as SqlArray
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** PreparedStatement parameter binders and ResultSet row mappers for TimescaleReadingStore. */
private[store] object StoreCodecs:
  def readHub(rows: ResultSet): HubRecord =
    HubRecord(
      HubId.trusted(rows.getString(1)),
      MetricsUrl.trusted(rows.getString(2)),
      instant(rows, 3, "create_time"),
      instant(rows, 4, "update_time"),
    )

  def readSensor(rows: ResultSet): SensorRecord =
    SensorRecord(
      HubId.trusted(rows.getString(1)),
      SensorId.trusted(rows.getString(2)),
      requiredString(rows, 3, "display_name"),
      requiredString(rows, 4, "mac"),
    )

  def readSample(hubId: HubId, sensorId: SensorId)(rows: ResultSet): SampleRecord =
    SampleRecord(
      hubId,
      sensorId,
      ResourceId.trusted(rows.getString(2)),
      requiredString(rows, 3, "metric"),
      requiredDouble(rows, 4, "value"),
      instant(rows, 1, "observed_at"),
      ResourceId.trusted(rows.getString(5)),
    )

  def readSampleForHub(hubId: HubId)(rows: ResultSet): SampleRecord =
    readSample(hubId, SensorId.trusted(rows.getString(6)))(rows)

  def readScrape(rows: ResultSet): ScrapeRecord =
    val scrapeId = rows.getString(3)
    val row = ScrapeRow(
      rows.getString(4),
      optionalInt(rows, 7),
      requiredInt(rows, 8, "sensor_count"),
      requiredInt(rows, 9, "sample_count"),
      optionalString(rows, 10),
      optionalString(rows, 11),
    )
    val outcome = row.outcome.getOrElse(throw IllegalStateException(s"Stored scrape $scrapeId has an unknown state."))
    ScrapeRecord(
      HubId.trusted(rows.getString(2)),
      ResourceId.trusted(scrapeId),
      instant(rows, 1, "started_at"),
      instant(rows, 5, "finished_at"),
      MetricsUrl.trusted(rows.getString(6)),
      outcome,
    )

  def readKey(rows: ResultSet): StoredKey =
    val bodySha256 = Option(rows.getBytes(4)).getOrElse(
      throw IllegalStateException("Stored idempotency key is missing its body digest.")
    )
    val fingerprint = RequestFingerprint(
      requiredString(rows, 1, "method"),
      requiredString(rows, 2, "path"),
      requiredString(rows, 3, "raw_query"),
      bodySha256,
    )
    StoredKey
      .fromRow(fingerprint, optionalInt(rows, 5), optionalString(rows, 6), Option(rows.getBytes(7)))
      .getOrElse(throw IllegalStateException("Stored idempotency key has an inconsistent response state."))

  def readCursor(rows: ResultSet): PageCursor =
    PageCursor(
      requiredString(rows, 1, "list_name"),
      requiredString(rows, 2, "fingerprint"),
      requiredString(rows, 3, "sort_key"),
    )

  def bindSensor(hubId: HubId, sensorId: SensorId)(statement: PreparedStatement): Unit =
    statement.setString(1, hubId.value)
    statement.setString(2, sensorId.value)

  def bindListHubs(after: Option[HubId], limit: Int)(statement: PreparedStatement): Unit =
    setFlag(statement, 1, after)
    setOptionalString(statement, 2, after.map(_.value))
    statement.setInt(3, limit)

  def bindUpdateMetricsUrl(id: HubId, metricsUrl: String, updateTime: Instant)(statement: PreparedStatement): Unit =
    statement.setString(1, metricsUrl)
    setInstant(statement, 2, updateTime)
    statement.setString(3, id.value)

  def bindHasChildren(hubId: HubId)(statement: PreparedStatement): Unit =
    statement.setString(1, hubId.value)
    statement.setString(2, hubId.value)
    statement.setString(3, hubId.value)

  def bindListSensors(hubId: HubId, after: Option[SensorId], limit: Int)(statement: PreparedStatement): Unit =
    statement.setString(1, hubId.value)
    setFlag(statement, 2, after)
    setOptionalString(statement, 3, after.map(_.value))
    statement.setInt(4, limit)

  def bindLatestSamplesForHub(hubId: HubId, sensorIds: SqlArray)(statement: PreparedStatement): Unit =
    statement.setString(1, hubId.value)
    statement.setArray(2, sensorIds)

  def bindFindSample(hubId: HubId, sensorId: SensorId, sampleId: ResourceId)(statement: PreparedStatement): Unit =
    bindSensor(hubId, sensorId)(statement)
    statement.setString(3, sampleId.value)

  def bindFindScrape(hubId: HubId, scrapeId: ResourceId)(statement: PreparedStatement): Unit =
    statement.setString(1, hubId.value)
    statement.setString(2, scrapeId.value)

  def bindPurgeKeys(cutoff: Instant)(statement: PreparedStatement): Unit =
    setInstant(statement, 1, cutoff)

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

  private def setInstant(statement: PreparedStatement, index: Int, value: Instant): Unit =
    statement.setObject(index, OffsetDateTime.ofInstant(value, ZoneOffset.UTC))

  private def setOptionalInstant(statement: PreparedStatement, index: Int, value: Option[Instant]): Unit =
    value match
      case Some(instant) => setInstant(statement, index, instant)
      case None          => statement.setNull(index, Types.TIMESTAMP_WITH_TIMEZONE)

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

  private def instant(rows: ResultSet, index: Int, column: String): Instant =
    Option(rows.getObject(index, classOf[OffsetDateTime]))
      .map(_.toInstant)
      .getOrElse(throw IllegalStateException(s"Stored row is missing required timestamp column $column."))

  private def requiredString(rows: ResultSet, index: Int, column: String): String =
    Option(rows.getString(index)).getOrElse(
      throw IllegalStateException(s"Stored row is missing required column $column.")
    )

  private def requiredDouble(rows: ResultSet, index: Int, column: String): Double =
    val number = rows.getDouble(index)
    if rows.wasNull() then throw IllegalStateException(s"Stored row is missing required column $column.")
    else number

  private def requiredInt(rows: ResultSet, index: Int, column: String): Int =
    val number = rows.getInt(index)
    if rows.wasNull() then throw IllegalStateException(s"Stored row is missing required column $column.")
    else number

  private def optionalString(rows: ResultSet, index: Int): Option[String] =
    Option(rows.getString(index))

  private def optionalInt(rows: ResultSet, index: Int): Option[Int] =
    val number = rows.getInt(index)
    if rows.wasNull() then None else Some(number)
