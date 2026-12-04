package chillmate.platform.scrape

import chillmate.platform.domain.*
import chillmate.platform.parse.ExpositionParser
import chillmate.platform.parse.ParseOutcome
import chillmate.platform.store.ReadingStore

import java.io.IOException
import java.time.Clock
import java.time.Instant

enum ScrapeAttempt:
  case Stored(record: ScrapeRecord)
  case Shed
  case Open

final class ScrapeService(
    fetcher: MetricsFetcher,
    parser: ExpositionParser,
    store: ReadingStore,
    clock: Clock,
    ids: IdSource
):
  private val latest = LatestExposition.open
  private val gate = HubFetchGate.production(readBody)

  def lastExposition(hubId: String): Option[String] =
    latest.recall(hubId)

  def scrape(hub: HubRecord, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeAttempt =
    val started = clock.instant()
    val fetched = gate.fetch(hub.id, hub.metricsUrl)
    val times = ScrapeClock(started, clock.instant(), clock.instant())
    remember(hub.id, fetched)
    outcome(hub, times, fetched, record)

  private def outcome(
      hub: HubRecord,
      times: ScrapeClock,
      fetched: HubFetch,
      record: Option[ScrapeRecord => IdempotencyWrite]
  ): ScrapeAttempt =
    fetched match
      case HubFetch.Shed => ScrapeAttempt.Shed
      case HubFetch.Open => ScrapeAttempt.Open
      case HubFetch.Text(text) => ScrapeAttempt.Stored(parsed(hub, times, text, record))
      case HubFetch.Invalid =>
        ScrapeAttempt.Stored(commit(hub, times, invalidWrite, record))
      case HubFetch.Status(code) =>
        val write = ScrapeWrite(Some(code), None, Some(ErrorCode.UpstreamStatus))
        ScrapeAttempt.Stored(commit(hub, times, write, record))
      case HubFetch.Unavailable =>
        val write = ScrapeWrite(None, None, Some(ErrorCode.UpstreamUnavailable))
        ScrapeAttempt.Stored(commit(hub, times, write, record))

  private def parsed(
      hub: HubRecord,
      times: ScrapeClock,
      text: String,
      record: Option[ScrapeRecord => IdempotencyWrite]
  ): ScrapeRecord =
    parser.parse(text) match
      case ParseOutcome.Rejected => commit(hub, times, invalidWrite, record)
      case ParseOutcome.Accepted(samples) =>
        commit(hub, times, ScrapeWrite(Some(200), Some(samples), None), record)

  private def commit(
      hub: HubRecord,
      times: ScrapeClock,
      write: ScrapeWrite,
      record: Option[ScrapeRecord => IdempotencyWrite]
  ): ScrapeRecord =
    store.commitScrape(
      hub.id,
      ids.resourceId(),
      times.started,
      times.finished,
      hub.metricsUrl,
      write.status,
      times.observed,
      write.gauges,
      write.failure,
      record
    )

  private def readBody(url: String): ReadBody =
    fetcher.fetch(url) match
      case FetchAttempt.Unreachable =>
        throw new IOException("The hub could not be reached.")
      case FetchAttempt.OverLimit(_, _) => ReadBody.Invalid
      case FetchAttempt.Loaded(status, _, _) if status != 200 => ReadBody.Status(status)
      case FetchAttempt.Loaded(_, contentType, _) if !plain(contentType) => ReadBody.Invalid
      case FetchAttempt.Loaded(_, _, body) =>
        BodyText.utf8(body) match
          case Some(text) => ReadBody.Text(text)
          case None       => ReadBody.Invalid

  private def remember(hubId: String, fetched: HubFetch): Unit =
    fetched match
      case HubFetch.Text(body) => latest.remember(hubId, body)
      case _                   => ()

  private def plain(contentType: String): Boolean =
    val lower = contentType.toLowerCase
    lower == "text/plain" || lower.startsWith("text/plain;")

  private def invalidWrite: ScrapeWrite =
    ScrapeWrite(Some(200), None, Some(ErrorCode.ExpositionInvalid))

  private final case class ScrapeClock(started: Instant, finished: Instant, observed: Instant)

  private final case class ScrapeWrite(
      status: Option[Int],
      gauges: Option[Vector[GaugeSample]],
      failure: Option[String]
  )
