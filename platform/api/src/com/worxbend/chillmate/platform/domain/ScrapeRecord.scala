package com.worxbend.chillmate.platform.domain

import java.time.Instant

final case class ScrapeRecord(
    hubId: HubId,
    scrapeId: ResourceId,
    startedAt: Instant,
    finishedAt: Instant,
    metricsUrl: String,
    outcome: ScrapeOutcome,
):
  require(startedAt != null && finishedAt != null, "Scrape timestamps must not be null.")
  require(!finishedAt.isBefore(startedAt), "Scrape finish time must not precede start time.")
  require(MetricsUrl.accept(metricsUrl).isDefined, "Invalid MetricsUrl.")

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
