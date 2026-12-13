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
import javax.sql.DataSource
import scala.annotation.tailrec

final class TimescaleReadingStore(dataSource: DataSource, ids: IdSource) extends ReadingStore:
  private val session = new JdbcSession(dataSource)

  def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[HubInsertError, HubRecord] =
    session.transaction { tx =>
      val inserted = session.update(tx, SqlText.insertHub)(StoreCodecs.bindInsertHub(hub))
      if inserted == 0 then Left(HubInsertError.AlreadyExists)
      else
        record.foreach(write => saveKey(tx, write(hub)))
        Right(hub)
    }

  def findHub(id: HubId): Option[HubRecord] =
    session.queryOne(SqlText.findHub, _.setString(1, id.value), StoreCodecs.readHub)

  def listHubs(after: Option[HubId], limit: Int): Vector[HubRecord] =
    session.queryAll(SqlText.listHubs, StoreCodecs.bindListHubs(after, limit), StoreCodecs.readHub)

  def updateMetricsUrl(id: HubId, metricsUrl: String, updateTime: Instant): Option[HubRecord] =
    val validated = MetricsUrl.trusted(metricsUrl)
    require(updateTime != null, "Hub updateTime must not be null.")
    session.transaction { tx =>
      val bind = StoreCodecs.bindUpdateMetricsUrl(id, validated.value, updateTime)
      val changed = session.update(tx, SqlText.updateMetricsUrl)(bind)
      if changed == 0 then None else findHubOn(tx, id)
    }

  def deleteHub(id: HubId, policy: DeletePolicy): DeleteResult =
    session.transaction { tx =>
      if lockHubOn(tx, id).isEmpty then DeleteResult.Missing
      else if policy == DeletePolicy.KeepChildren && hasChildren(tx, id) then DeleteResult.Blocked
      else
        session.execute(tx, SqlText.deleteHub)(_.setString(1, id.value))
        DeleteResult.Deleted
    }

  def findSensor(hubId: HubId, sensorId: SensorId): Option[SensorRecord] =
    session.queryOne(SqlText.findSensor, StoreCodecs.bindSensor(hubId, sensorId), StoreCodecs.readSensor)

  def listSensors(hubId: HubId, after: Option[SensorId], limit: Int): Vector[SensorRecord] =
    session.queryAll(SqlText.listSensors, StoreCodecs.bindListSensors(hubId, after, limit), StoreCodecs.readSensor)

  def latestSamples(hubId: HubId, sensorId: SensorId): Vector[SampleRecord] =
    val rows = session.queryAll(
      SqlText.latestSamples,
      StoreCodecs.bindSensor(hubId, sensorId),
      StoreCodecs.readSample(hubId, sensorId),
    )
    rows.sortBy(sample => Families.rank(sample.metric))

  override def latestSamplesForHub(hubId: HubId, sensorIds: Vector[SensorId]): Map[SensorId, Vector[SampleRecord]] =
    val distinctIds = sensorIds.distinct
    if distinctIds.isEmpty then Map.empty
    else
      val grouped = queryLatestSamplesForHub(hubId, distinctIds).groupBy(_.sensorId)
      distinctIds.iterator
        .map(id => id -> grouped.getOrElse(id, Vector.empty).sortBy(sample => Families.rank(sample.metric)))
        .toMap

  def findSample(hubId: HubId, sensorId: SensorId, sampleId: ResourceId): Option[SampleRecord] =
    session.queryOne(
      SqlText.findSample,
      StoreCodecs.bindFindSample(hubId, sensorId, sampleId),
      StoreCodecs.readSample(hubId, sensorId),
    )

  def listSamples(query: SampleQuery): Vector[SampleRecord] =
    session.queryAll(
      SqlText.listSamples,
      StoreCodecs.bindListSamples(query),
      StoreCodecs.readSample(query.hubId, query.sensorId),
    )

  def findScrape(hubId: HubId, scrapeId: ResourceId): Option[ScrapeRecord] =
    session.queryOne(SqlText.findScrape, StoreCodecs.bindFindScrape(hubId, scrapeId), StoreCodecs.readScrape)

  def listScrapes(hubId: HubId, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord] =
    session.queryAll(
      SqlText.listScrapes,
      StoreCodecs.bindListScrapes(hubId, after, limit),
      StoreCodecs.readScrape,
    )

  def commitScrape(commit: ScrapeCommit, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeRecord =
    session.transaction { tx =>
      // Lock the parent hub row to serialize against deleteHub KeepChildren checks and concurrent sensor inserts.
      val _ = lockHubOn(tx, commit.hubId)
      writeScrapeOn(tx, commit, record)
    }

  override def commitScrapeIfPresent(
      commit: ScrapeCommit,
      record: Option[ScrapeRecord => IdempotencyWrite],
  ): Option[ScrapeRecord] =
    session.transaction { tx =>
      // Lock the parent hub row to serialize against deleteHub and skip writes if the hub was deleted mid-scrape.
      if lockHubOn(tx, commit.hubId).isEmpty then None
      else Some(writeScrapeOn(tx, commit, record))
    }

  def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim =
    session.transaction { tx =>
      val cutoff = request.receivedAt.minus(IdempotencyRequest.Retention)
      session.execute(tx, SqlText.purgeKeys)(StoreCodecs.bindPurgeKeys(cutoff))
      claimKey(tx, request, retriesRemaining = 1)
    }

  def completeIdempotency(write: IdempotencyWrite): Unit =
    session.transaction(tx => saveKey(tx, write))

  def abandonIdempotency(key: String): Unit =
    session.uncancelableTransaction(tx => session.execute(tx, SqlText.abandonKey)(_.setString(1, key)))

  def putCursor(token: String, cursor: PageCursor, createdAt: Instant): Unit =
    session.transaction { tx =>
      session.execute(tx, SqlText.insertCursor)(StoreCodecs.bindInsertCursor(token, cursor, createdAt))
    }

  def findCursor(token: String): Option[PageCursor] =
    session.queryOne(SqlText.findCursor, _.setString(1, token), StoreCodecs.readCursor)

  private def findHubOn(tx: JdbcSession.Tx, id: HubId): Option[HubRecord] =
    session.selectOne(tx, SqlText.findHub, _.setString(1, id.value), StoreCodecs.readHub)

  private def lockHubOn(tx: JdbcSession.Tx, id: HubId): Option[HubRecord] =
    session.selectOne(tx, SqlText.lockHub, _.setString(1, id.value), StoreCodecs.readHub)

  private def queryLatestSamplesForHub(hubId: HubId, sensorIds: Vector[SensorId]): Vector[SampleRecord] =
    session.readOnly { tx =>
      session.withTextArray(tx, sensorIds.map(_.value)) { sensorArray =>
        session.selectAll(
          tx,
          SqlText.latestSamplesForHub,
          StoreCodecs.bindLatestSamplesForHub(hubId, sensorArray),
          StoreCodecs.readSampleForHub(hubId),
        )
      }
    }

  private def hasChildren(tx: JdbcSession.Tx, id: HubId): Boolean =
    session
      .selectOne(tx, SqlText.hasChildren, StoreCodecs.bindHasChildren(id), _.getBoolean(1))
      .contains(true)

  private def sensorsOn(tx: JdbcSession.Tx, hubId: HubId): Vector[SensorRecord] =
    session.selectAll(tx, SqlText.sensorsOfHub, _.setString(1, hubId.value), StoreCodecs.readSensor)

  private def writeScrapeOn(
      tx: JdbcSession.Tx,
      commit: ScrapeCommit,
      record: Option[ScrapeRecord => IdempotencyWrite],
  ): ScrapeRecord =
    val plan = ScrapePlan.of(commit, sensorsOn(tx, commit.hubId), ids)
    session.executeBatch(tx, SqlText.insertSensor, plan.newSensors)((statement, sensor) =>
      StoreCodecs.bindInsertSensor(sensor)(statement)
    )
    session.executeBatch(tx, SqlText.insertSample, plan.samples)((statement, sample) =>
      StoreCodecs.bindInsertSample(sample)(statement)
    )
    session.execute(tx, SqlText.insertScrape)(StoreCodecs.bindInsertScrape(plan.record))
    record.foreach(write => saveKey(tx, write(plan.record)))
    plan.record

  @tailrec
  private def claimKey(
      tx: JdbcSession.Tx,
      request: IdempotencyRequest,
      retriesRemaining: Int,
  ): IdempotencyClaim =
    if session.update(tx, SqlText.insertKey)(StoreCodecs.bindInsertKey(request)) == 1 then IdempotencyClaim.Proceed
    else
      loadKey(tx, request.key) match
        case Some(stored)                 => stored.claimFor(request.fingerprint)
        case None if retriesRemaining > 0 => claimKey(tx, request, retriesRemaining - 1)
        case None                         => IdempotencyClaim.InFlight

  private def saveKey(tx: JdbcSession.Tx, write: IdempotencyWrite): Unit =
    session.execute(tx, SqlText.completeKey)(StoreCodecs.bindCompleteKey(write))

  private def loadKey(tx: JdbcSession.Tx, key: String): Option[StoredKey] =
    session.selectOne(tx, SqlText.findKey, _.setString(1, key), StoreCodecs.readKey)
end TimescaleReadingStore

object TimescaleReadingStore:
  /** PostgreSQL SQLSTATE for a unique key violation. */
  @deprecated("Store inserts handle conflicts with SQL ON CONFLICT DO NOTHING.", "0.1.0")
  val UniqueViolation: String = "23505"
