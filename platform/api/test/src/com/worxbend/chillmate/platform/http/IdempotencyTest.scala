package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.ExpositionParser
import com.worxbend.chillmate.platform.parse.ParseOutcome
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.scrape.MetricsFetcher
import com.worxbend.chillmate.platform.scrape.ReadBody
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.test.UniTest

class IdempotencyTest extends UniTest:
  private val FirstKey = "123e4567-e89b-12d3-a456-426614174001"
  private val SecondKey = "123e4567-e89b-12d3-a456-426614174002"
  private val WaitSeconds = 5L

  test("a failed keyed request frees its key while another keyed request runs") {
    val parser = new BlockingParser
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, parser, TemperatureHub)
    assert(server.route(createHub("hall", None)).statusCode == 201)
    val failed = new AtomicReference[Option[Response]](None)
    val worker = Thread.ofVirtual().start(() => failed.set(Some(server.route(scrapeHall(FirstKey)))))
    assert(parser.entered.await(WaitSeconds, TimeUnit.SECONDS))
    assert(server.route(createHub("attic", Some(SecondKey))).statusCode == 201)
    parser.release.countDown()
    worker.join()
    assert(failed.get().map(_.statusCode) == Some(500))
    val retried = server.route(scrapeHall(FirstKey))
    assert(retried.statusCode == 201)
  }

  private def createHub(id: String, key: Option[String]): Request =
    val request = Request
      .post(s"http://127.0.0.1/v1/hubs?hub_id=$id")
      .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
    key.fold(request)(value => request.setHeader("Idempotency-Key", value))

  private def scrapeHall(key: String): Request =
    Request.post("http://127.0.0.1/v1/hubs/hall:scrape").setHeader("Idempotency-Key", key)

  /** Blocks the first parse until released, then fails it. Later parses use the real parser. */
  private final class BlockingParser extends ExpositionParser:
    val entered: CountDownLatch = new CountDownLatch(1)
    val release: CountDownLatch = new CountDownLatch(1)
    private val first = new AtomicBoolean(true)

    def parse(body: String): ParseOutcome =
      if first.getAndSet(false) then
        entered.countDown()
        release.await(WaitSeconds, TimeUnit.SECONDS)
        throw new IllegalStateException("parser failed")
      else PrometheusTextParser().parse(body)

  private object TemperatureHub extends MetricsFetcher:
    def fetch(url: String): ReadBody = ReadBody.Text(ApiFixture.TemperatureLine)
