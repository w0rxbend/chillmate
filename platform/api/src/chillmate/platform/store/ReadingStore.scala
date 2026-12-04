package chillmate.platform.store

import chillmate.platform.domain.*

import java.time.Instant

trait ReadingStore:
  def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[String, HubRecord]
  def findHub(id: String): Option[HubRecord]
  def listHubs(after: Option[String], limit: Int): Vector[HubRecord]
  def updateMetricsUrl(id: String, metricsUrl: String, updateTime: Instant): Option[HubRecord]
  def deleteHub(id: String, force: Boolean): DeleteResult
  def findSensor(hubId: String, sensorId: String): Option[SensorRecord]
  def listSensors(hubId: String, after: Option[String], limit: Int): Vector[SensorRecord]
  def latestSamples(hubId: String, sensorId: String): Vector[SampleRecord]
  def findSample(hubId: String, sensorId: String, sampleId: String): Option[SampleRecord]
  def listSamples(
      hubId: String,
      sensorId: String,
      metric: Option[String],
      start: Option[Instant],
      end: Option[Instant],
      after: Option[SampleKey],
      limit: Int
  ): Vector[SampleRecord]
  def findScrape(hubId: String, scrapeId: String): Option[ScrapeRecord]
  def listScrapes(hubId: String, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord]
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
  ): ScrapeRecord
  def claimIdempotency(
      key: String,
      method: String,
      path: String,
      rawQuery: String,
      bodySha256: Array[Byte],
      receivedAt: Instant
  ): IdempotencyClaim
  def abandonIdempotency(key: String): Unit
  def completeIdempotency(write: IdempotencyWrite): Unit
  def putCursor(token: String, listName: String, fingerprint: String, sortKey: String, createdAt: Instant): Unit
  def findCursor(token: String): Option[(String, String, String)]
