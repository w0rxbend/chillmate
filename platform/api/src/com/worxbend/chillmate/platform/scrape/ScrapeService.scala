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
  private type Capture = Either[ScrapeOutcome.Failed, Vector[GaugeSample]]
  private type CompletedFetch = HubFetch.Text | HubFetch.Invalid.type | HubFetch.Status | HubFetch.Unavailable.type

  def lastExposition(hubId: HubId): Option[String] =
    latest.recall(hubId.value)

  def scrape(hub: HubRecord, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeAttempt =
    val started = clock.instant()
    val fetched = gate.fetch(hub.id.value, hub.metricsUrl)
    val end = clock.instant()
    val finished = if end.isBefore(started) then started else end
    val times = ScrapeTimes(started, finished, finished)
    fetched match
      case HubFetch.Shed => ScrapeAttempt.Shed
      case HubFetch.Open => ScrapeAttempt.Open
      case completed @ (_: HubFetch.Text | HubFetch.Invalid | _: HubFetch.Status | HubFetch.Unavailable) =>
        val (capture, rawBody) = captureOf(completed)
        val commit = ScrapeCommit(hub.id, ids.resourceId(), times, hub.metricsUrl, capture)
        recordOutcome(commit, rawBody, record)

  private def captureOf(fetched: CompletedFetch): (Capture, Option[String]) =
    fetched match
      case HubFetch.Text(text)   => (parsed(text), Some(text))
      case HubFetch.Invalid      => (Left(ScrapeOutcome.expositionInvalid), None)
      case HubFetch.Status(code) => (Left(ScrapeOutcome.upstreamStatus(code)), None)
      case HubFetch.Unavailable  => (Left(ScrapeOutcome.upstreamUnavailable), None)

  private def recordOutcome(
      commit: ScrapeCommit,
      rawBody: Option[String],
      record: Option[ScrapeRecord => IdempotencyWrite],
  ): ScrapeAttempt =
    store.commitScrapeIfPresent(commit, record) match
      case Some(saved) =>
        rawBody.foreach(body => latest.remember(commit.hubId.value, body))
        ScrapeAttempt.Stored(saved)
      case None => ScrapeAttempt.MissingHub

  private def parsed(text: String): Capture =
    parser.parse(text) match
      case ParseOutcome.Rejected          => Left(ScrapeOutcome.expositionInvalid)
      case ParseOutcome.Accepted(samples) => Right(samples)
