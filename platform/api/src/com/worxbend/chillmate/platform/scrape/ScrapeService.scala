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
import com.worxbend.chillmate.platform.store.ScrapeStore

import java.time.Clock

final class ScrapeService(
    gate: HubFetchGate,
    latest: LatestExposition,
    parser: ExpositionParser,
    store: ScrapeStore,
    clock: Clock,
    ids: IdSource,
):
  def lastExposition(hubId: HubId): Option[String] =
    latest.recall(hubId.value)

  def scrape(hub: HubRecord, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeAttempt =
    val started = clock.instant()
    val fetched = gate.fetch(hub.id.value, hub.metricsUrl)
    val end = clock.instant()
    val finished = if end.isBefore(started) then started else end
    val times = ScrapeTimes(started, finished, finished)
    fetched match
      case HubFetch.Shed         => ScrapeAttempt.Shed
      case HubFetch.Open         => ScrapeAttempt.Open
      case HubFetch.Text(text)   => recordOutcome(hub, times, parsed(text), Some(text), record)
      case HubFetch.Invalid      => recordOutcome(hub, times, Left(ScrapeOutcome.expositionInvalid), None, record)
      case HubFetch.Status(code) => recordOutcome(hub, times, Left(ScrapeOutcome.upstreamStatus(code)), None, record)
      case HubFetch.Unavailable  => recordOutcome(hub, times, Left(ScrapeOutcome.upstreamUnavailable), None, record)

  private def recordOutcome(
      hub: HubRecord,
      times: ScrapeTimes,
      capture: Either[ScrapeOutcome.Failed, Vector[GaugeSample]],
      rawBody: Option[String],
      record: Option[ScrapeRecord => IdempotencyWrite],
  ): ScrapeAttempt =
    commit(hub, times, capture, record) match
      case Some(saved) =>
        rawBody.foreach(body => latest.remember(hub.id.value, body))
        ScrapeAttempt.Stored(saved)
      case None => ScrapeAttempt.MissingHub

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
