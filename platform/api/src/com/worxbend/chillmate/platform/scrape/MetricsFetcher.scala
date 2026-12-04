package com.worxbend.chillmate.platform.scrape

/** One GET of a hub metrics URL. A transport failure is thrown, so the gate's retry policy can see it. */
trait MetricsFetcher:
  def fetch(url: String): ReadBody
