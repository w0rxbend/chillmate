package com.worxbend.chillmate.platform.domain

import java.time.Instant

final case class ScrapeRecord(
    hubId: HubId,
    scrapeId: ResourceId,
    startedAt: Instant,
    finishedAt: Instant,
    metricsUrl: String,
    outcome: ScrapeOutcome,
)

object ScrapeRecord:
  def of(commit: ScrapeCommit, outcome: ScrapeOutcome): ScrapeRecord =
    ScrapeRecord(
      commit.hubId,
      commit.scrapeId,
      commit.times.started,
      commit.times.finished,
      commit.metricsUrl,
      outcome,
    )
