package com.worxbend.chillmate.platform.store

import com.worxbend.chillmate.platform.domain.DeletePolicy
import com.worxbend.chillmate.platform.domain.DeleteResult
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubInsertError
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdempotencyClaim
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.PageCursor
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.SampleRecord
import com.worxbend.chillmate.platform.domain.ScrapeCommit
import com.worxbend.chillmate.platform.domain.ScrapeKey
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SensorRecord

import java.time.Instant

trait IdempotencyStore:
  def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim
  def abandonIdempotency(key: String): Unit
  def completeIdempotency(write: IdempotencyWrite): Unit

trait CursorStore:
  def putCursor(token: String, cursor: PageCursor, createdAt: Instant): Unit
  def findCursor(token: String): Option[PageCursor]

trait ScrapeStore:
  def commitScrape(commit: ScrapeCommit, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeRecord

  /** Commits `commit` only when the parent hub still exists. Transactional stores override this atomically under a hub lock. */
  def commitScrapeIfPresent(
      commit: ScrapeCommit,
      record: Option[ScrapeRecord => IdempotencyWrite],
  ): Option[ScrapeRecord]

trait ReadingStore extends IdempotencyStore, CursorStore, ScrapeStore:
  def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[HubInsertError, HubRecord]
  def findHub(id: HubId): Option[HubRecord]
  def listHubs(after: Option[HubId], limit: Int): Vector[HubRecord]
  def updateMetricsUrl(id: HubId, metricsUrl: String, updateTime: Instant): Option[HubRecord]
  def deleteHub(id: HubId, policy: DeletePolicy): DeleteResult
  def findSensor(hubId: HubId, sensorId: SensorId): Option[SensorRecord]
  def listSensors(hubId: HubId, after: Option[SensorId], limit: Int): Vector[SensorRecord]
  def latestSamples(hubId: HubId, sensorId: SensorId): Vector[SampleRecord]
  def latestSamplesForHub(hubId: HubId, sensorIds: Vector[SensorId]): Map[SensorId, Vector[SampleRecord]] =
    sensorIds.distinct.iterator.map(sensorId => sensorId -> latestSamples(hubId, sensorId)).toMap
  def findSample(hubId: HubId, sensorId: SensorId, sampleId: ResourceId): Option[SampleRecord]
  def listSamples(query: SampleQuery): Vector[SampleRecord]
  def findScrape(hubId: HubId, scrapeId: ResourceId): Option[ScrapeRecord]
  def listScrapes(hubId: HubId, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord]

  override def commitScrapeIfPresent(
      commit: ScrapeCommit,
      record: Option[ScrapeRecord => IdempotencyWrite],
  ): Option[ScrapeRecord] =
    if findHub(commit.hubId).isEmpty then None else Some(commitScrape(commit, record))
