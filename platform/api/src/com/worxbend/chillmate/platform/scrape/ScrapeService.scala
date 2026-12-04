package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.domain.GaugeSample
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdSource
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.ScrapeCommit
import com.worxbend.chillmate.platform.domain.ScrapeFailure
import com.worxbend.chillmate.platform.domain.ScrapeOutcome
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.ScrapeTimes
import com.worxbend.chillmate.platform.parse.ExpositionParser
import com.worxbend.chillmate.platform.parse.ParseOutcome
import com.worxbend.chillmate.platform.store.ReadingStore

import java.time.Clock

final class ScrapeService(
    gate: HubFetchGate,
    latest: LatestExposition,
    parser: ExpositionParser,
    store: ReadingStore,
    clock: Clock,
    ids: IdSource,
):
  def lastExposition(hubId: HubId): Option[String] =
    latest.recall(hubId.value)

  def scrape(hub: HubRecord, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeAttempt =
    val started = clock.instant()
    val fetched = gate.fetch(hub.id.value, hub.metricsUrl)
    val times = ScrapeTimes(started, clock.instant(), clock.instant())
    remember(hub.id, fetched)
    fetched match
      case HubFetch.Shed         => ScrapeAttempt.Shed
      case HubFetch.Open         => ScrapeAttempt.Open
      case HubFetch.Text(text)   => ScrapeAttempt.Stored(commit(hub, times, parsed(text), record))
      case HubFetch.Invalid      => ScrapeAttempt.Stored(commit(hub, times, Left(invalid), record))
      case HubFetch.Status(code) =>
        ScrapeAttempt.Stored(commit(hub, times, failed(ScrapeFailure.UpstreamStatus, Some(code)), record))
      case HubFetch.Unavailable =>
        ScrapeAttempt.Stored(commit(hub, times, failed(ScrapeFailure.UpstreamUnavailable, None), record))

  private def parsed(text: String): Either[ScrapeOutcome.Failed, Vector[GaugeSample]] =
    parser.parse(text) match
      case ParseOutcome.Rejected          => Left(invalid)
      case ParseOutcome.Accepted(samples) => Right(samples)

  private def commit(
      hub: HubRecord,
      times: ScrapeTimes,
      capture: Either[ScrapeOutcome.Failed, Vector[GaugeSample]],
      record: Option[ScrapeRecord => IdempotencyWrite],
  ): ScrapeRecord =
    store.commitScrape(ScrapeCommit(hub.id, ids.resourceId(), times, hub.metricsUrl, capture), record)

  private def remember(hubId: HubId, fetched: HubFetch): Unit =
    fetched match
      case HubFetch.Text(body) => latest.remember(hubId.value, body)
      case _                   => ()

  private def failed(failure: ScrapeFailure, status: Option[Int]): Either[ScrapeOutcome.Failed, Vector[GaugeSample]] =
    Left(ScrapeOutcome.Failed(failure, status))

  /** The hub answered 200, but the body was not a usable exposition. */
  private def invalid: ScrapeOutcome.Failed =
    ScrapeOutcome.Failed(ScrapeFailure.ExpositionInvalid, Some(ScrapeOutcome.UpstreamOk))
