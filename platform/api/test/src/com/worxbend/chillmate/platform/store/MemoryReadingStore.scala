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
import com.worxbend.chillmate.platform.domain.MetricsUrl
import com.worxbend.chillmate.platform.domain.PageCursor
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleKey
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.SampleRecord
import com.worxbend.chillmate.platform.domain.ScrapeCommit
import com.worxbend.chillmate.platform.domain.ScrapeKey
import com.worxbend.chillmate.platform.domain.ScrapePlan
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SensorRecord
import com.worxbend.chillmate.platform.domain.StoredKey

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

/** In-memory store for tests. Every change runs under one lock, so ids are drawn in a stable order. */
final class MemoryReadingStore(ids: IdSource) extends ReadingStore:
  private given Ordering[Instant] = Ordering.fromLessThan(_.isBefore(_))
  private val gate = new Object
  private val state = new AtomicReference(MemoryReadingStore.State.Empty)

  def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[HubInsertError, HubRecord] =
    gate.synchronized {
      val current = state.get
      if current.hubs.exists(_.id == hub.id) then Left(HubInsertError.AlreadyExists)
      else
        val added = current.copy(hubs = (current.hubs :+ hub).sortBy(_.id))
        state.set(record.fold(added)(write => added.withKey(write(hub))))
        Right(hub)
    }

  def findHub(id: HubId): Option[HubRecord] =
    state.get.hubs.find(_.id == id)

  def listHubs(after: Option[HubId], limit: Int): Vector[HubRecord] =
    state.get.hubs.filter(hub => after.forall(cursor => hub.id.value > cursor.value)).take(limit)

  def updateMetricsUrl(id: HubId, metricsUrl: String, updateTime: Instant): Option[HubRecord] =
    val validated = MetricsUrl.trusted(metricsUrl)
    require(updateTime != null, "Hub updateTime must not be null.")
    gate.synchronized {
      val current = state.get
      current.hubs.find(_.id == id).map { hub =>
        val updated = hub.copy(metricsUrl = validated.value, updateTime = updateTime)
        state.set(current.copy(hubs = current.hubs.map(item => if item.id == id then updated else item)))
        updated
      }
    }

  def deleteHub(id: HubId, policy: DeletePolicy): DeleteResult =
    gate.synchronized {
      val current = state.get
      if !current.hubs.exists(_.id == id) then DeleteResult.Missing
      else if policy == DeletePolicy.KeepChildren && current.hasChildren(id) then DeleteResult.Blocked
      else
        state.set(
          current.copy(
            hubs = current.hubs.filterNot(_.id == id),
            sensors = current.sensors.filterNot(_.hubId == id),
            samples = current.samples.filterNot(_.hubId == id),
            scrapes = current.scrapes.filterNot(_.hubId == id),
          )
        )
        DeleteResult.Deleted
    }

  def findSensor(hubId: HubId, sensorId: SensorId): Option[SensorRecord] =
    state.get.sensors.find(sensor => sensor.hubId == hubId && sensor.sensorId == sensorId)

  def listSensors(hubId: HubId, after: Option[SensorId], limit: Int): Vector[SensorRecord] =
    state.get.sensors
      .filter(sensor => sensor.hubId == hubId && after.forall(cursor => sensor.sensorId.value > cursor.value))
      .sortBy(_.sensorId)
      .take(limit)

  def latestSamples(hubId: HubId, sensorId: SensorId): Vector[SampleRecord] =
    val rows = state.get.samples.filter(sample => sample.hubId == hubId && sample.sensorId == sensorId)
    latestByMetric(rows)

  override def latestSamplesForHub(hubId: HubId, sensorIds: Vector[SensorId]): Map[SensorId, Vector[SampleRecord]] =
    val distinctIds = sensorIds.distinct
    if distinctIds.isEmpty then Map.empty
    else
      val wanted = distinctIds.toSet
      val grouped = state.get.samples
        .filter(sample => sample.hubId == hubId && wanted.contains(sample.sensorId))
        .groupBy(_.sensorId)
      distinctIds.iterator.map(id => id -> latestByMetric(grouped.getOrElse(id, Vector.empty))).toMap

  private def latestByMetric(rows: Vector[SampleRecord]): Vector[SampleRecord] =
    val newest = rows
      .groupBy(_.metric)
      .values
      .flatMap(group => group.sortBy(sample => (sample.observedAt, sample.sampleId)).lastOption)
      .toVector
    newest.sortBy(sample => Families.rank(sample.metric))

  def findSample(hubId: HubId, sensorId: SensorId, sampleId: ResourceId): Option[SampleRecord] =
    state.get.samples.find { sample =>
      sample.hubId == hubId && sample.sensorId == sensorId && sample.sampleId == sampleId
    }

  def listSamples(query: SampleQuery): Vector[SampleRecord] =
    state.get.samples
      .filter(sample => matches(sample, query))
      .sortBy(sample => (sample.observedAt, sample.metric, sample.sampleId))
      .take(query.limit)

  def findScrape(hubId: HubId, scrapeId: ResourceId): Option[ScrapeRecord] =
    state.get.scrapes.find(scrape => scrape.hubId == hubId && scrape.scrapeId == scrapeId)

  def listScrapes(hubId: HubId, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord] =
    state.get.scrapes
      .filter(scrape => scrape.hubId == hubId && after.forall(key => isBefore(scrape, key)))
      .sortBy(scrape => (scrape.startedAt, scrape.scrapeId))
      .reverse
      .take(limit)

  def commitScrape(commit: ScrapeCommit, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeRecord =
    gate.synchronized {
      writeScrapeLocked(state.get, commit, record)
    }

  override def commitScrapeIfPresent(
      commit: ScrapeCommit,
      record: Option[ScrapeRecord => IdempotencyWrite],
  ): Option[ScrapeRecord] =
    gate.synchronized {
      val current = state.get
      if !current.hubs.exists(_.id == commit.hubId) then None
      else Some(writeScrapeLocked(current, commit, record))
    }

  private def writeScrapeLocked(
      current: MemoryReadingStore.State,
      commit: ScrapeCommit,
      record: Option[ScrapeRecord => IdempotencyWrite],
  ): ScrapeRecord =
    val plan = ScrapePlan.of(commit, current.sensors.filter(_.hubId == commit.hubId), ids)
    val seen = scala.collection.mutable.HashSet.from(current.sensors.map(sensor => (sensor.hubId, sensor.sensorId)))
    plan.newSensors.foreach { sensor =>
      if !seen.add((sensor.hubId, sensor.sensorId)) then
        throw IllegalStateException(
          s"Duplicate sensor primary key (${sensor.hubId.value}, ${sensor.sensorId.value})."
        )
    }
    val stored = current.copy(
      sensors = (current.sensors ++ plan.newSensors).sortBy(sensor => (sensor.hubId, sensor.sensorId)),
      samples = current.samples ++ plan.samples,
      scrapes = current.scrapes :+ plan.record,
    )
    state.set(record.fold(stored)(write => stored.withKey(write(plan.record))))
    plan.record

  def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim =
    gate.synchronized {
      val current = state.get
      val live = current.keys.filter(_.receivedAt.plus(IdempotencyRequest.Retention).isAfter(request.receivedAt))
      live.find(_.key == request.key) match
        case Some(entry) =>
          state.set(current.copy(keys = live))
          entry.stored.claimFor(request.fingerprint)
        case None =>
          val entry = MemoryReadingStore.KeyEntry(
            request.key,
            StoredKey.inFlight(request.fingerprint),
            request.receivedAt,
          )
          state.set(current.copy(keys = live :+ entry))
          IdempotencyClaim.Proceed
    }

  def abandonIdempotency(key: String): Unit =
    gate.synchronized {
      val current = state.get
      state.set(current.copy(keys = current.keys.filterNot(row => row.key == key && row.stored.isInFlight)))
    }

  def completeIdempotency(write: IdempotencyWrite): Unit =
    gate.synchronized(state.set(state.get.withKey(write)))

  def putCursor(token: String, cursor: PageCursor, createdAt: Instant): Unit =
    gate.synchronized {
      val current = state.get
      state.set(current.copy(cursors = current.cursors.updated(token, cursor)))
    }

  def findCursor(token: String): Option[PageCursor] =
    state.get.cursors.get(token)

  private def matches(sample: SampleRecord, query: SampleQuery): Boolean =
    val window = query.window
    sample.hubId == query.hubId &&
    sample.sensorId == query.sensorId &&
    window.metric.forall(_ == sample.metric) &&
    window.start.forall(bound => !sample.observedAt.isBefore(bound)) &&
    window.end.forall(bound => sample.observedAt.isBefore(bound)) &&
    query.after.forall(key => isAfter(sample, key))

  private def isAfter(sample: SampleRecord, key: SampleKey): Boolean =
    sample.observedAt.isAfter(key.observedAt) ||
      (sample.observedAt == key.observedAt && sample.metric > key.metric) ||
      (sample.observedAt == key.observedAt && sample.metric == key.metric &&
        sample.sampleId.value > key.sampleId.value)

  private def isBefore(scrape: ScrapeRecord, key: ScrapeKey): Boolean =
    scrape.startedAt.isBefore(key.startedAt) ||
      (scrape.startedAt == key.startedAt && scrape.scrapeId.value < key.scrapeId.value)
end MemoryReadingStore

object MemoryReadingStore:
  private final case class KeyEntry(key: String, stored: StoredKey, receivedAt: Instant)

  private final case class State(
      hubs: Vector[HubRecord],
      sensors: Vector[SensorRecord],
      samples: Vector[SampleRecord],
      scrapes: Vector[ScrapeRecord],
      keys: Vector[KeyEntry],
      cursors: Map[String, PageCursor],
  ):
    def hasChildren(id: HubId): Boolean =
      sensors.exists(_.hubId == id) || samples.exists(_.hubId == id) || scrapes.exists(_.hubId == id)

    def withKey(write: IdempotencyWrite): State =
      copy(keys = keys.map(row => if row.key == write.key then row.copy(stored = row.stored.completed(write)) else row))

  private object State:
    val Empty: State = State(Vector.empty, Vector.empty, Vector.empty, Vector.empty, Vector.empty, Map.empty)
