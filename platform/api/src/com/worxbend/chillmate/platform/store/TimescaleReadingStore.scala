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
    session.queryAll(
      SqlText.listHubs,
      statement =>
        StoreCodecs.setFlag(statement, 1, after)
        StoreCodecs.setOptionalString(statement, 2, after.map(_.value))
        statement.setInt(3, limit)
      ,
      StoreCodecs.readHub,
    )

  def updateMetricsUrl(id: HubId, metricsUrl: String, updateTime: Instant): Option[HubRecord] =
    session.transaction { tx =>
      val changed = session.update(tx, SqlText.updateMetricsUrl) { statement =>
        statement.setString(1, metricsUrl)
        StoreCodecs.setInstant(statement, 2, updateTime)
        statement.setString(3, id.value)
      }
      if changed == 0 then None else findHubOn(tx, id)
    }

  def deleteHub(id: HubId, policy: DeletePolicy): DeleteResult =
    session.transaction { tx =>
      if lockHubOn(tx, id).isEmpty then DeleteResult.Missing
      else if policy == DeletePolicy.KeepChildren && hasChildren(tx, id) then DeleteResult.Blocked
      else
        session.update(tx, SqlText.deleteHub)(_.setString(1, id.value))
        DeleteResult.Deleted
    }

  def findSensor(hubId: HubId, sensorId: SensorId): Option[SensorRecord] =
    session.queryOne(SqlText.findSensor, StoreCodecs.bindSensor(hubId, sensorId), StoreCodecs.readSensor)

  def listSensors(hubId: HubId, after: Option[SensorId], limit: Int): Vector[SensorRecord] =
    session.queryAll(
      SqlText.listSensors,
      statement =>
        statement.setString(1, hubId.value)
        StoreCodecs.setFlag(statement, 2, after)
        StoreCodecs.setOptionalString(statement, 3, after.map(_.value))
        statement.setInt(4, limit)
      ,
      StoreCodecs.readSensor,
    )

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
      val rows = session.readOnly { tx =>
        session.withTextArray(tx, distinctIds.map(_.value)) { sensorArray =>
          session.selectAll(
            tx,
            SqlText.latestSamplesForHub,
            statement =>
              statement.setString(1, hubId.value)
              statement.setArray(2, sensorArray)
            ,
            StoreCodecs.readSampleForHub(hubId),
          )
        }
      }
      val grouped = rows.groupBy(_.sensorId)
      distinctIds.iterator
        .map(id => id -> grouped.getOrElse(id, Vector.empty).sortBy(sample => Families.rank(sample.metric)))
        .toMap

  def findSample(hubId: HubId, sensorId: SensorId, sampleId: ResourceId): Option[SampleRecord] =
    session.queryOne(
      SqlText.findSample,
      statement =>
        StoreCodecs.bindSensor(hubId, sensorId)(statement)
        statement.setString(3, sampleId.value)
      ,
      StoreCodecs.readSample(hubId, sensorId),
    )

  def listSamples(query: SampleQuery): Vector[SampleRecord] =
    session.queryAll(
      SqlText.listSamples,
      StoreCodecs.bindListSamples(query),
      StoreCodecs.readSample(query.hubId, query.sensorId),
    )

  def findScrape(hubId: HubId, scrapeId: ResourceId): Option[ScrapeRecord] =
    session.queryOne(
      SqlText.findScrape,
      statement =>
        statement.setString(1, hubId.value)
        statement.setString(2, scrapeId.value)
      ,
      StoreCodecs.readScrape,
    )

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
      val plan = ScrapePlan.of(commit, sensorsOn(tx, commit.hubId), ids)
      plan.newSensors.foreach(sensor => session.update(tx, SqlText.insertSensor)(StoreCodecs.bindInsertSensor(sensor)))
      plan.samples.foreach(sample => session.update(tx, SqlText.insertSample)(StoreCodecs.bindInsertSample(sample)))
      session.update(tx, SqlText.insertScrape)(StoreCodecs.bindInsertScrape(plan.record))
      record.foreach(write => saveKey(tx, write(plan.record)))
      plan.record
    }

  def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim =
    session.transaction { tx =>
      session.update(tx, SqlText.purgeKeys) { statement =>
        StoreCodecs.setInstant(statement, 1, request.receivedAt.minus(IdempotencyRequest.Retention))
      }
      claimKey(tx, request, retriesRemaining = 1)
    }

  def completeIdempotency(write: IdempotencyWrite): Unit =
    session.transaction(tx => saveKey(tx, write))

  def abandonIdempotency(key: String): Unit =
    session.transaction(tx => session.update(tx, SqlText.abandonKey)(_.setString(1, key)))

  def putCursor(token: String, cursor: PageCursor, createdAt: Instant): Unit =
    session.transaction(tx => session.update(tx, SqlText.insertCursor)(StoreCodecs.bindInsertCursor(token, cursor, createdAt)))

  def findCursor(token: String): Option[PageCursor] =
    session.queryOne(SqlText.findCursor, _.setString(1, token), StoreCodecs.readCursor)

  private def findHubOn(tx: JdbcSession.Tx, id: HubId): Option[HubRecord] =
    session.selectAll(tx, SqlText.findHub, _.setString(1, id.value), StoreCodecs.readHub).headOption

  private def lockHubOn(tx: JdbcSession.Tx, id: HubId): Option[HubRecord] =
    session.selectAll(tx, SqlText.lockHub, _.setString(1, id.value), StoreCodecs.readHub).headOption

  private def hasChildren(tx: JdbcSession.Tx, id: HubId): Boolean =
    session
      .selectAll(
        tx,
        SqlText.hasChildren,
        statement =>
          statement.setString(1, id.value)
          statement.setString(2, id.value)
          statement.setString(3, id.value)
        ,
        _.getBoolean(1),
      )
      .headOption
      .contains(true)

  private def sensorsOn(tx: JdbcSession.Tx, hubId: HubId): Vector[SensorRecord] =
    session.selectAll(tx, SqlText.sensorsOfHub, _.setString(1, hubId.value), StoreCodecs.readSensor)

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
    val _ = session.update(tx, SqlText.completeKey)(StoreCodecs.bindCompleteKey(write))

  private def loadKey(tx: JdbcSession.Tx, key: String): Option[StoredKey] =
    session.selectAll(tx, SqlText.findKey, _.setString(1, key), StoreCodecs.readKey).headOption
end TimescaleReadingStore

object TimescaleReadingStore:
  /** PostgreSQL SQLSTATE for a unique key violation. */
  val UniqueViolation: String = "23505"
