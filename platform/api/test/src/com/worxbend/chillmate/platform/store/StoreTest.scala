package com.worxbend.chillmate.platform.store

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.Loopback
import com.worxbend.chillmate.platform.Reply
import com.worxbend.chillmate.platform.ScriptedFetcher
import com.worxbend.chillmate.platform.domain.DeletePolicy
import com.worxbend.chillmate.platform.domain.DeleteResult
import com.worxbend.chillmate.platform.domain.GaugeSample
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
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.ScrapeTimes
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SensorRecord
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.http.Paging
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.scrape.LatestExposition
import com.worxbend.chillmate.platform.scrape.ScrapeService

import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import wvlet.uni.control.Control
import wvlet.uni.http.Request
import wvlet.uni.json.JSON
import wvlet.uni.test.UniTest

class StoreTest extends UniTest:
  test("repeatedGaugeInsertsAnotherRow") {
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.LivingRoom), Reply.text(ApiFixture.LivingRoom))
    withHall(fetcher) { loop =>
      assert(scrape(loop).statusCode == 201)
      assert(scrape(loop).statusCode == 201)
      val response = samples(loop)
      assert(response.statusCode == 200)
      val body = ApiFixture.json(response)
      assert(ApiFixture.arrayField(body, "samples").length == 12)
    }
  }

  test("successLeavesErrorDetailNull") {
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.LivingRoom))
    withHall(fetcher) { loop =>
      val response = scrape(loop)
      assert(response.statusCode == 201)
      val saved = ApiFixture.json(response)
      assert(ApiFixture.stringField(saved, "state") == "SUCCEEDED")
      assert(saved.get("error_detail").isEmpty)
      assert(saved.get("error_code").isEmpty)
    }
  }

  test("errorDetailIsTheFixedSentence") {
    val conflict =
      "mijia_temperature_celsius{name=\"living-room\",mac=\"A4:C1:38:00:00:02\"} 1\n"
    val badLabel = "mijia_temperature_celsius{name=\"li\\\"x\",mac=\"AA\"} 1\n"
    val fetcher = new ScriptedFetcher(
      Reply.unreachable,
      Reply.unreachable,
      Reply.status(302),
      Reply.text(badLabel),
      Reply.text(ApiFixture.TemperatureLine),
      Reply.text(conflict),
    )
    withHall(fetcher) { loop =>
      assert(scrape(loop).statusCode == 201)
      assert(scrape(loop).statusCode == 201)
      assert(scrape(loop).statusCode == 201)
      assert(scrape(loop).statusCode == 201)
      assert(scrape(loop).statusCode == 201)
      val listResponse = scrapes(loop)
      assert(listResponse.statusCode == 200)
      val rows = ApiFixture.arrayField(ApiFixture.json(listResponse), "scrapes")
      assert(sentence(rows, "UPSTREAM_UNAVAILABLE") == "The hub could not be reached.")
      assert(sentence(rows, "UPSTREAM_STATUS") == "The hub returned an HTTP status other than 200.")
      assert(sentence(rows, "EXPOSITION_INVALID") == "The metrics exposition was rejected.")
      val conflictSentence = "A sensor id on this hub is already stored with a different MAC."
      assert(sentence(rows, "SENSOR_CONFLICT") == conflictSentence)
    }
  }

  test("listSensors fetches latest samples in one batch for the returned page without N+1 calls") {
    val exposition =
      """mijia_temperature_celsius{name="attic",mac="A4:C1:38:00:00:01"} 19.5
        |mijia_temperature_celsius{name="cellar",mac="A4:C1:38:00:00:02"} 14.0
        |mijia_temperature_celsius{name="hall",mac="A4:C1:38:00:00:03"} 21.0
        |""".stripMargin
    val ids = new SequenceIds
    val backing = new MemoryReadingStore(ids)
    val spy = new CountingStore(backing)
    val server = ApiFixture.platform(spy, ids, new PrometheusTextParser(), new ScriptedFetcher(Reply.text(exposition)))

    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "main")).statusCode == 201)
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/main:scrape")).statusCode == 201)

    val response = server.route(Request.get("http://127.0.0.1/v1/hubs/main/sensors?page_size=2"))
    assert(response.statusCode == 200)
    val body = ApiFixture.json(response)
    val sensors = ApiFixture.arrayField(body, "sensors")
    assert(sensors.length == 2)
    assert(ApiFixture.stringField(body, "next_page_token").nonEmpty)
    assert(spy.singleLatestCalls.get == 0)
    assert(spy.batchedLatestCalls.get == 1)
    assert(spy.lastBatchedIds.get == Vector(SensorId.trusted("attic"), SensorId.trusted("cellar")))
  }

  test("ReadingStore default latestSamplesForHub delegates to latestSamples per distinct sensor") {
    val ids = new SequenceIds
    val backing = new MemoryReadingStore(ids)
    val hall = HubId.trusted("hall")
    val server = ApiFixture.platform(backing, ids, new PrometheusTextParser(), new ScriptedFetcher(Reply.text(ApiFixture.TemperatureLine)))
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape")).statusCode == 201)

    val defaultOnly = new DefaultBatchDelegate(backing)
    val living = SensorId.trusted("living-room")
    val missing = SensorId.trusted("missing")
    val fetched = defaultOnly.latestSamplesForHub(hall, Vector(living, missing, living))
    assert(fetched(living) == backing.latestSamples(hall, living))
    assert(fetched(missing).isEmpty)
    assert(defaultOnly.latestSamplesForHub(hall, Vector.empty).isEmpty)
  }

  test("MemoryReadingStore enforces composite (hubId, sensorId) primary-key uniqueness atomically") {
    val fixedToken = "aaaaaaaaaaaaaaaaaaaa"
    val seq = new SequenceIds
    val collidingIds = new IdSource:
      def resourceId(): ResourceId = seq.resourceId()
      def sensorToken(): String = fixedToken
      def pageToken(): String = seq.pageToken()
      def requestId(): String = seq.requestId()

    val store = new MemoryReadingStore(collidingIds)
    val hall = HubId.trusted("hall")
    val attic = HubId.trusted("attic")
    val times = ScrapeTimes(ApiFixture.When, ApiFixture.When, ApiFixture.When)
    assert(store.insertHub(ApiFixture.hub("hall"), None).isRight)
    assert(store.insertHub(ApiFixture.hub("attic"), None).isRight)

    // Two different non-hub-shaped names on the same hub receive the same sensorToken -> PK collision within one scrape.
    val intraScrapeCollision = ScrapeCommit(
      hall,
      seq.resourceId(),
      times,
      ApiFixture.MetricsUrl,
      Right(
        Vector(
          GaugeSample("mijia_temperature_celsius", "Room A", "A4:C1:38:00:00:01", 21.0),
          GaugeSample("mijia_temperature_celsius", "Room B", "A4:C1:38:00:00:02", 22.0),
        )
      ),
    )
    val _ = intercept[IllegalStateException](store.commitScrape(intraScrapeCollision, None))
    assert(store.listSensors(hall, None, 10).isEmpty)
    assert(store.listScrapes(hall, None, 10).isEmpty)

    // Store one sensor with fixedToken on hall, then try a second sensor with fixedToken on hall -> rejected atomically.
    val firstCommit = ScrapeCommit(
      hall,
      seq.resourceId(),
      times,
      ApiFixture.MetricsUrl,
      Right(Vector(GaugeSample("mijia_temperature_celsius", "Room A", "A4:C1:38:00:00:01", 21.0))),
    )
    assert(store.commitScrape(firstCommit, None).scrapeId == firstCommit.scrapeId)
    assert(store.listSensors(hall, None, 10).size == 1)

    val crossScrapeCollision = ScrapeCommit(
      hall,
      seq.resourceId(),
      times,
      ApiFixture.MetricsUrl,
      Right(Vector(GaugeSample("mijia_temperature_celsius", "Room B", "A4:C1:38:00:00:02", 22.0))),
    )
    val _ = intercept[IllegalStateException](store.commitScrape(crossScrapeCollision, None))
    assert(store.listSensors(hall, None, 10).size == 1)
    assert(store.listScrapes(hall, None, 10).size == 1)

    // Same sensorId on a different hub (attic) is allowed by the composite (hubId, sensorId) primary key.
    val otherHubCommit = ScrapeCommit(
      attic,
      seq.resourceId(),
      times,
      ApiFixture.MetricsUrl,
      Right(Vector(GaugeSample("mijia_temperature_celsius", "Room B", "A4:C1:38:00:00:02", 22.0))),
    )
    assert(store.commitScrape(otherHubCommit, None).scrapeId == otherHubCommit.scrapeId)
    assert(store.listSensors(attic, None, 10).map(_.sensorId) == Vector(SensorId.fromToken(fixedToken)))
  }

  test("MemoryReadingStore commitScrapeIfPresent returns None for missing hub without inserting orphaned rows") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val missing = HubId.trusted("ghost")
    val commit = ScrapeCommit(
      missing,
      ids.resourceId(),
      ScrapeTimes(ApiFixture.When, ApiFixture.When, ApiFixture.When),
      ApiFixture.MetricsUrl,
      Right(Vector(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:00:00:01", 21.0))),
    )
    var writerInvoked = false
    val writer = Some((_: ScrapeRecord) => {
      writerInvoked = true
      IdempotencyWrite(ApiFixture.IdempotencyKey, 201, Some("application/json"), Array.emptyByteArray)
    })

    assert(store.commitScrapeIfPresent(commit, writer).isEmpty)
    assert(!writerInvoked)
    assert(store.listSensors(missing, None, 10).isEmpty)
    assert(store.listScrapes(missing, None, 10).isEmpty)
    assert(store.latestSamples(missing, SensorId.trusted("living-room")).isEmpty)
  }

  test("ReadingStore default commitScrapeIfPresent checks findHub before delegating to commitScrape") {
    val ids = new SequenceIds
    val backing = new MemoryReadingStore(ids)
    val hall = HubId.trusted("hall")
    val missing = HubId.trusted("ghost")
    assert(backing.insertHub(ApiFixture.hub("hall"), None).isRight)
    val defaultOnly = new DefaultBatchDelegate(backing)

    val missingCommit = ScrapeCommit(
      missing,
      ids.resourceId(),
      ScrapeTimes(ApiFixture.When, ApiFixture.When, ApiFixture.When),
      ApiFixture.MetricsUrl,
      Right(Vector(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:00:00:01", 21.0))),
    )
    var writerInvoked = false
    val writer = Some((_: ScrapeRecord) => {
      writerInvoked = true
      IdempotencyWrite(ApiFixture.IdempotencyKey, 201, Some("application/json"), Array.emptyByteArray)
    })
    assert(defaultOnly.commitScrapeIfPresent(missingCommit, writer).isEmpty)
    assert(!writerInvoked)
    assert(backing.listSensors(missing, None, 10).isEmpty)
    assert(backing.listScrapes(missing, None, 10).isEmpty)

    val commit = ScrapeCommit(
      hall,
      ids.resourceId(),
      ScrapeTimes(ApiFixture.When, ApiFixture.When, ApiFixture.When),
      ApiFixture.MetricsUrl,
      Right(Vector(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:00:00:01", 21.0))),
    )
    val saved = defaultOnly.commitScrapeIfPresent(commit, None)
    assert(saved.map(_.scrapeId) == Some(commit.scrapeId))
    assert(backing.findScrape(hall, commit.scrapeId) == saved)
  }

  test("ForwardingReadingStore forwards latestSamplesForHub and commitScrapeIfPresent to delegate") {
    val ids = new SequenceIds
    val backing = new MemoryReadingStore(ids)
    val hall = HubId.trusted("hall")
    val living = SensorId.trusted("living-room")
    assert(backing.insertHub(ApiFixture.hub("hall"), None).isRight)
    val commitCalls = new AtomicInteger(0)
    val batchedCalls = new AtomicInteger(0)
    val singleCalls = new AtomicInteger(0)
    val spy = new ForwardingReadingStore(backing):
      override def latestSamples(hubId: HubId, sensorId: SensorId): Vector[SampleRecord] =
        singleCalls.incrementAndGet()
        super.latestSamples(hubId, sensorId)
      override def latestSamplesForHub(hubId: HubId, sensorIds: Vector[SensorId]): Map[SensorId, Vector[SampleRecord]] =
        batchedCalls.incrementAndGet()
        super.latestSamplesForHub(hubId, sensorIds)
      override def commitScrapeIfPresent(
          commit: ScrapeCommit,
          record: Option[ScrapeRecord => IdempotencyWrite],
      ): Option[ScrapeRecord] =
        commitCalls.incrementAndGet()
        super.commitScrapeIfPresent(commit, record)
    val forwarding = new ForwardingReadingStore(spy) {}

    val commit = ScrapeCommit(
      hall,
      ids.resourceId(),
      ScrapeTimes(ApiFixture.When, ApiFixture.When, ApiFixture.When),
      ApiFixture.MetricsUrl,
      Right(Vector(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:00:00:01", 21.0))),
    )
    val saved = forwarding.commitScrapeIfPresent(commit, None)
    assert(saved.map(_.scrapeId) == Some(commit.scrapeId))
    assert(commitCalls.get == 1)

    val latest = forwarding.latestSamplesForHub(hall, Vector(living))
    assert(latest(living).length == 1)
    assert(batchedCalls.get == 1)
    assert(singleCalls.get == 0)
  }

  test("Paging accepts a narrow CursorStore without implementing ReadingStore") {
    val ids = new SequenceIds
    val cursors = scala.collection.mutable.HashMap.empty[String, PageCursor]
    val cursorStore = new CursorStore:
      def putCursor(token: String, cursor: PageCursor, createdAt: Instant): Unit =
        cursors.update(token, cursor)
      def findCursor(token: String): Option[PageCursor] =
        cursors.get(token)
    val paging = new Paging(cursorStore, ids, ApiFixture.clock)
    val rows = Vector(ApiFixture.hub("attic"), ApiFixture.hub("hall"))

    val page = paging.issuePageResponse(rows, 1, Paging.hubs)(_.id.value, hub => JSON.JSONString(hub.id.value))
    val token = ApiFixture.stringField(ApiFixture.json(page), "next_page_token")
    assert(paging.resolveCursor(Some(token), Paging.hubs, "req-cursor") == Right(Some("attic")))
  }

  test("ScrapeService only caches LatestExposition after commitScrapeIfPresent succeeds") {
    val ids = new SequenceIds
    val backing = new MemoryReadingStore(ids)
    val hub = ApiFixture.hub("hall")
    assert(backing.insertHub(hub, None).isRight)
    val failingStore = new ForwardingReadingStore(backing):
      override def commitScrapeIfPresent(
          commit: ScrapeCommit,
          record: Option[ScrapeRecord => IdempotencyWrite],
      ): Option[ScrapeRecord] =
        throw new IllegalStateException("db write failed")
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.LivingRoom))
    val service = new ScrapeService(
      ApiFixture.openGate(fetcher.fetch),
      LatestExposition.open,
      new PrometheusTextParser(),
      failingStore,
      ApiFixture.clock,
      ids,
    )

    val _ = intercept[IllegalStateException](service.scrape(hub, None))
    assert(service.lastExposition(hub.id).isEmpty)
  }

  test("MemoryReadingStore.updateMetricsUrl fails fast on invalid metricsUrl or null updateTime") {
    val store = new MemoryReadingStore(new SequenceIds)
    val hub = ApiFixture.hub("hall")
    val missing = HubId.trusted("ghost")
    assert(store.insertHub(hub, None) == Right(hub))

    val invalidUrls = Vector[String](
      null,
      "",
      "https://127.0.0.1/metrics",
      "http://127.0.0.1/other",
      "http://user:top-secret@127.0.0.1/metrics",
    )
    invalidUrls.foreach { badUrl =>
      Vector(hub.id, missing).foreach { id =>
        val err = intercept[IllegalArgumentException](store.updateMetricsUrl(id, badUrl, ApiFixture.When))
        assert(err.getMessage == "Invalid MetricsUrl.")
        assert(!err.getMessage.contains("top-secret"))
      }
    }

    Vector(hub.id, missing).foreach { id =>
      val err = intercept[IllegalArgumentException](store.updateMetricsUrl(id, "http://127.0.0.2/metrics", null))
      assert(err.getMessage.contains("updateTime"))
    }

    assert(store.findHub(hub.id) == Some(hub))
  }

  private def withHall(fetcher: ScriptedFetcher)(check: Loopback => Unit): Unit =
    Control.withResource(Loopback.open(fetcher)) { loop =>
      assert(ApiFixture.createHub(loop, "hall").statusCode == 201)
      check(loop)
    }

  private def scrape(loop: Loopback): wvlet.uni.http.Response =
    loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))

  private def samples(loop: Loopback): wvlet.uni.http.Response =
    loop.send(Request.get(loop.url("/v1/hubs/hall/sensors/living-room/samples")))

  private def scrapes(loop: Loopback): wvlet.uni.http.Response =
    loop.send(Request.get(loop.url("/v1/hubs/hall/scrapes?page_size=20")))

  private def sentence(rows: Seq[JSON.JSONValue], code: String): String =
    val found = rows.collectFirst {
      case obj: JSON.JSONObject if obj.get("error_code").contains(JSON.JSONString(code)) =>
        ApiFixture.stringField(obj, "error_detail")
    }
    found.getOrElse(throw IllegalStateException(s"Missing $code."))

  private abstract class AbstractReadingStoreDelegate(delegate: ReadingStore) extends ReadingStore:
    def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[HubInsertError, HubRecord] =
      delegate.insertHub(hub, record)
    def findHub(id: HubId): Option[HubRecord] = delegate.findHub(id)
    def listHubs(after: Option[HubId], limit: Int): Vector[HubRecord] = delegate.listHubs(after, limit)
    def updateMetricsUrl(id: HubId, metricsUrl: String, updateTime: Instant): Option[HubRecord] =
      delegate.updateMetricsUrl(id, metricsUrl, updateTime)
    def deleteHub(id: HubId, policy: DeletePolicy): DeleteResult = delegate.deleteHub(id, policy)
    def findSensor(hubId: HubId, sensorId: SensorId): Option[SensorRecord] = delegate.findSensor(hubId, sensorId)
    def listSensors(hubId: HubId, after: Option[SensorId], limit: Int): Vector[SensorRecord] =
      delegate.listSensors(hubId, after, limit)
    def latestSamples(hubId: HubId, sensorId: SensorId): Vector[SampleRecord] =
      delegate.latestSamples(hubId, sensorId)
    def findSample(hubId: HubId, sensorId: SensorId, sampleId: ResourceId): Option[SampleRecord] =
      delegate.findSample(hubId, sensorId, sampleId)
    def listSamples(query: SampleQuery): Vector[SampleRecord] = delegate.listSamples(query)
    def findScrape(hubId: HubId, scrapeId: ResourceId): Option[ScrapeRecord] = delegate.findScrape(hubId, scrapeId)
    def listScrapes(hubId: HubId, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord] =
      delegate.listScrapes(hubId, after, limit)
    def commitScrape(commit: ScrapeCommit, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeRecord =
      delegate.commitScrape(commit, record)
    def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim = delegate.claimIdempotency(request)
    def abandonIdempotency(key: String): Unit = delegate.abandonIdempotency(key)
    def completeIdempotency(write: IdempotencyWrite): Unit = delegate.completeIdempotency(write)
    def putCursor(token: String, cursor: PageCursor, createdAt: Instant): Unit = delegate.putCursor(token, cursor, createdAt)
    def findCursor(token: String): Option[PageCursor] = delegate.findCursor(token)

  private abstract class ForwardingReadingStore(delegate: ReadingStore) extends AbstractReadingStoreDelegate(delegate):
    override def latestSamplesForHub(hubId: HubId, sensorIds: Vector[SensorId]): Map[SensorId, Vector[SampleRecord]] =
      delegate.latestSamplesForHub(hubId, sensorIds)
    override def commitScrapeIfPresent(
        commit: ScrapeCommit,
        record: Option[ScrapeRecord => IdempotencyWrite],
    ): Option[ScrapeRecord] =
      delegate.commitScrapeIfPresent(commit, record)

  private final class CountingStore(delegate: ReadingStore) extends ForwardingReadingStore(delegate):
    val singleLatestCalls = new AtomicInteger(0)
    val batchedLatestCalls = new AtomicInteger(0)
    val lastBatchedIds = new AtomicReference[Vector[SensorId]](Vector.empty)

    override def latestSamples(hubId: HubId, sensorId: SensorId): Vector[SampleRecord] =
      singleLatestCalls.incrementAndGet()
      delegate.latestSamples(hubId, sensorId)

    override def latestSamplesForHub(hubId: HubId, sensorIds: Vector[SensorId]): Map[SensorId, Vector[SampleRecord]] =
      batchedLatestCalls.incrementAndGet()
      lastBatchedIds.set(sensorIds)
      delegate.latestSamplesForHub(hubId, sensorIds)

  private final class DefaultBatchDelegate(delegate: ReadingStore) extends AbstractReadingStoreDelegate(delegate)
