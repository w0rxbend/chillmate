package com.worxbend.chillmate.platform.domain

/** One finished fetch to store. Right holds the parsed gauges; Left is a fetch or parse failure. */
final case class ScrapeCommit(
    hubId: HubId,
    scrapeId: ResourceId,
    times: ScrapeTimes,
    metricsUrl: String,
    capture: Either[ScrapeOutcome.Failed, Vector[GaugeSample]],
):
  require(MetricsUrl.accept(metricsUrl).isDefined, "Invalid MetricsUrl.")
