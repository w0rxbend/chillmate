package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.domain.GaugeSample
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdSource
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.ScrapeCommit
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
    val finished = clock.instant()
    val times = ScrapeTimes(started, finished, finished)
    def store(capture: Either[ScrapeOutcome.Failed, Vector[GaugeSample]]): ScrapeAttempt =
      commit(hub, times, capture, record) match
        case Some(saved) =>
          remember(hub.id, fetched)
          ScrapeAttempt.Stored(saved)
        case None => ScrapeAttempt.MissingHub
    fetched match
      case HubFetch.Shed         => ScrapeAttempt.Shed
      case HubFetch.Open         => ScrapeAttempt.Open
      case HubFetch.Text(text)   => store(parsed(text))
      case HubFetch.Invalid      => store(Left(ScrapeOutcome.expositionInvalid))
      case HubFetch.Status(code) => store(Left(ScrapeOutcome.upstreamStatus(code)))
      case HubFetch.Unavailable  => store(Left(ScrapeOutcome.upstreamUnavailable))

  private def parsed(text: String): Either[ScrapeOutcome.Failed, Vector[GaugeSample]] =
    parser.parse(text) match
      case ParseOutcome.Rejected          => Left(ScrapeOutcome.expositionInvalid)
      case ParseOutcome.Accepted(samples) => Right(samples)

  private def commit(
      hub: HubRecord,
      times: ScrapeTimes,
      capture: Either[ScrapeOutcome.Failed, Vector[GaugeSample]],
      record: Option[ScrapeRecord => IdempotencyWrite],
  ): Option[ScrapeRecord] =
    store.commitScrapeIfPresent(ScrapeCommit(hub.id, ids.resourceId(), times, hub.metricsUrl, capture), record)

  private def remember(hubId: HubId, fetched: HubFetch): Unit =
    fetched match
      case HubFetch.Text(body) => latest.remember(hubId.value, body)
      case _                   => ()
