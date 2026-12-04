package chillmate.platform.store

import chillmate.platform.domain.*

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Arrays

final class MemoryReadingStore(ids: IdSource) extends ReadingStore:
  private given Ordering[Instant] = Ordering.fromLessThan(_.isBefore(_))
  private val gate = new Object
  private var hubs = Vector.empty[HubRecord]
  private var sensors = Vector.empty[SensorRecord]
  private var samples = Vector.empty[SampleRecord]
  private var scrapes = Vector.empty[ScrapeRecord]
  private var keys = Vector.empty[KeyRow]
  private var cursors = Vector.empty[CursorRow]

  def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[String, HubRecord] =
    gate.synchronized {
      if hubs.exists(_.id == hub.id) then Left("exists")
      else
        hubs = (hubs :+ hub).sortBy(_.id)
        record.foreach(write => saveKey(write(hub)))
        Right(hub)
    }

  def findHub(id: String): Option[HubRecord] =
    gate.synchronized(hubs.find(_.id == id))

  def listHubs(after: Option[String], limit: Int): Vector[HubRecord] =
    gate.synchronized {
      hubs.filter(hub => after.forall(cursor => hub.id > cursor)).take(limit)
    }

  def updateMetricsUrl(id: String, metricsUrl: String, updateTime: Instant): Option[HubRecord] =
    gate.synchronized {
      hubs.find(_.id == id).map { hub =>
        val updated = hub.copy(metricsUrl = metricsUrl, updateTime = updateTime)
        hubs = hubs.map(item => if item.id == id then updated else item)
        updated
      }
    }

  def deleteHub(id: String, force: Boolean): DeleteResult =
    gate.synchronized {
      if !hubs.exists(_.id == id) then DeleteResult.Missing
      else if !force && hasChildren(id) then DeleteResult.Blocked
      else
        samples = samples.filterNot(_.hubId == id)
        sensors = sensors.filterNot(_.hubId == id)
        scrapes = scrapes.filterNot(_.hubId == id)
        hubs = hubs.filterNot(_.id == id)
        DeleteResult.Deleted
    }

  def findSensor(hubId: String, sensorId: String): Option[SensorRecord] =
    gate.synchronized(sensors.find(sensor => sensor.hubId == hubId && sensor.sensorId == sensorId))

  def listSensors(hubId: String, after: Option[String], limit: Int): Vector[SensorRecord] =
    gate.synchronized {
      sensors
        .filter(sensor => sensor.hubId == hubId && after.forall(cursor => sensor.sensorId > cursor))
        .sortBy(_.sensorId)
        .take(limit)
    }

  def latestSamples(hubId: String, sensorId: String): Vector[SampleRecord] =
    gate.synchronized {
      val rows = samples.filter(sample => sample.hubId == hubId && sample.sensorId == sensorId)
      val newest = rows.groupBy(_.metric).values.flatMap { group =>
        group.sortBy(sample => (sample.observedAt, sample.sampleId)).lastOption
      }.toVector
      newest.sortBy(sample => Families.rank(sample.metric))
    }

  def findSample(hubId: String, sensorId: String, sampleId: String): Option[SampleRecord] =
    gate.synchronized {
      samples.find { sample =>
        sample.hubId == hubId && sample.sensorId == sensorId && sample.sampleId == sampleId
      }
    }

  def listSamples(
      hubId: String,
      sensorId: String,
      metric: Option[String],
      start: Option[Instant],
      end: Option[Instant],
      after: Option[SampleKey],
      limit: Int
  ): Vector[SampleRecord] =
    gate.synchronized {
      samples
        .filter { sample =>
          sample.hubId == hubId &&
          sample.sensorId == sensorId &&
          metric.forall(_ == sample.metric) &&
          start.forall(bound => !sample.observedAt.isBefore(bound)) &&
          end.forall(bound => sample.observedAt.isBefore(bound)) &&
          after.forall { key =>
            sampleAfter(sample, key)
          }
        }
        .sortBy(sample => (sample.observedAt, sample.metric, sample.sampleId))
        .take(limit)
    }

  def findScrape(hubId: String, scrapeId: String): Option[ScrapeRecord] =
    gate.synchronized(scrapes.find(scrape => scrape.hubId == hubId && scrape.scrapeId == scrapeId))

  def listScrapes(hubId: String, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord] =
    gate.synchronized {
      scrapes
        .filter(scrape => scrape.hubId == hubId && after.forall(key => scrapeBefore(scrape, key)))
        .sortBy(scrape => (scrape.startedAt, scrape.scrapeId))
        .reverse
        .take(limit)
    }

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
    gate.synchronized {
      val stored = gauges match
        case None =>
          failed(hubId, scrapeId, startedAt, finishedAt, metricsUrl, httpStatus, failure)
        case Some(rows) =>
          SensorPlan.assign(hubId, sensors.filter(_.hubId == hubId), rows, () => ids.sensorToken()) match
            case SensorPlan.Conflict =>
              failed(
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
                if group.isNew then sensors = (sensors :+ group.sensor).sortBy(sensor => (sensor.hubId, sensor.sensorId))
              }
              val created = groups.flatMap { group =>
                group.gauges.map { gauge =>
                  SampleRecord(
                    hubId,
                    group.sensor.sensorId,
                    ids.resourceId(),
                    gauge.metric,
                    gauge.value,
                    observedAt,
                    scrapeId
                  )
                }
              }
              samples = samples ++ created
              ScrapeRecord(
                hubId,
                scrapeId,
                ScrapeState.Succeeded,
                startedAt,
                finishedAt,
                metricsUrl,
                httpStatus,
                groups.size,
                created.size,
                None,
                None
              )
      scrapes = scrapes :+ stored
      record.foreach(write => saveKey(write(stored)))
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
    gate.synchronized {
      val live = keys.filter(row => row.receivedAt.plus(24, ChronoUnit.HOURS).isAfter(receivedAt))
      keys = live
      live.find(_.key == key) match
        case None =>
          keys = keys :+ KeyRow(key, method, path, rawQuery, bodySha256, None, None, None, receivedAt)
          IdempotencyClaim.Proceed
        case Some(row) if !sameRequest(row, method, path, rawQuery, bodySha256) =>
          IdempotencyClaim.Mismatch
        case Some(row) =>
          (row.status, row.body) match
            case (Some(status), Some(body)) => IdempotencyClaim.Replay(status, row.contentType, body)
            case _                           => IdempotencyClaim.InFlight
    }

  def abandonIdempotency(key: String): Unit =
    gate.synchronized {
      keys = keys.filterNot(row => row.key == key && row.status.isEmpty)
    }

  def completeIdempotency(write: IdempotencyWrite): Unit =
    gate.synchronized(saveKey(write))

  def putCursor(token: String, listName: String, fingerprint: String, sortKey: String, createdAt: Instant): Unit =
    gate.synchronized {
      cursors = cursors.filterNot(_.token == token) :+ CursorRow(token, listName, fingerprint, sortKey, createdAt)
    }

  def findCursor(token: String): Option[(String, String, String)] =
    gate.synchronized(cursors.find(_.token == token).map(row => (row.listName, row.fingerprint, row.sortKey)))

  private def hasChildren(id: String): Boolean =
    sensors.exists(_.hubId == id) || samples.exists(_.hubId == id) || scrapes.exists(_.hubId == id)

  private def failed(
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

  private def saveKey(write: IdempotencyWrite): Unit =
    keys = keys.map { row =>
      if row.key == write.key then
        row.copy(status = Some(write.status), contentType = write.contentType, body = Some(write.body))
      else row
    }

  private def sameRequest(row: KeyRow, method: String, path: String, rawQuery: String, hash: Array[Byte]): Boolean =
    row.method == method && row.path == path && row.rawQuery == rawQuery && Arrays.equals(row.bodySha256, hash)

  private def sampleAfter(sample: SampleRecord, key: SampleKey): Boolean =
    sample.observedAt.isAfter(key.observedAt) ||
      (sample.observedAt == key.observedAt && sample.metric > key.metric) ||
      (sample.observedAt == key.observedAt && sample.metric == key.metric && sample.sampleId > key.sampleId)

  private def scrapeBefore(scrape: ScrapeRecord, key: ScrapeKey): Boolean =
    scrape.startedAt.isBefore(key.startedAt) ||
      (scrape.startedAt == key.startedAt && scrape.scrapeId < key.scrapeId)

  private final case class KeyRow(
      key: String,
      method: String,
      path: String,
      rawQuery: String,
      bodySha256: Array[Byte],
      status: Option[Int],
      contentType: Option[String],
      body: Option[Array[Byte]],
      receivedAt: Instant
  )

  private final case class CursorRow(
      token: String,
      listName: String,
      fingerprint: String,
      sortKey: String,
      createdAt: Instant
  )
