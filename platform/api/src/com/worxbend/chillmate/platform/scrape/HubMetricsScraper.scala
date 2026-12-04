package com.worxbend.chillmate.platform.scrape

import wvlet.uni.http.HttpSyncClient

/** Reads hub metrics with the shared client. The client binding owns the client and closes it. */
final class HubMetricsScraper(client: HttpSyncClient) extends MetricsFetcher:
  def fetch(url: String): ReadBody = MetricsRead.read(client, url)
