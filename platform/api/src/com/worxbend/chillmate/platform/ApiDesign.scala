package com.worxbend.chillmate.platform

import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.IdSource
import com.worxbend.chillmate.platform.http.PlatformServer
import com.worxbend.chillmate.platform.parse.ExpositionParser
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.scrape.HubFetchGate
import com.worxbend.chillmate.platform.scrape.HubMetricsScraper
import com.worxbend.chillmate.platform.scrape.LatestExposition
import com.worxbend.chillmate.platform.scrape.MetricsFetcher
import com.worxbend.chillmate.platform.scrape.ScrapeService
import com.worxbend.chillmate.platform.store.ReadingStore
import com.worxbend.chillmate.platform.store.ScrapeStore
import com.worxbend.chillmate.platform.store.TimescaleReadingStore

import java.time.Clock
import javax.sql.DataSource
import wvlet.uni.design.Design
import wvlet.uni.http.HttpSyncClient

object ApiDesign:
  /** Owns HttpSyncClient and closes PlatformServer in pre-shutdown before closing the client. */
  def design(
      config: ServerConfig,
      clock: Clock,
      ids: IdSource,
      dataSource: DataSource,
      syncClient: HttpSyncClient,
  ): Design =
    Design.newDesign
      .bindInstance[ServerConfig](config)
      .bindInstance[Clock](clock)
      .bindInstance[IdSource](ids)
      .bindInstance[DataSource](dataSource)
      .bindInstance[HttpSyncClient](syncClient)
      .onShutdown(_.close())
      .bindImpl[ExpositionParser, PrometheusTextParser]
      .bindImpl[MetricsFetcher, HubMetricsScraper]
      .bindProvider[MetricsFetcher, HubFetchGate](fetcher => HubFetchGate.production(fetcher.fetch))
      .bindInstance[LatestExposition](LatestExposition.open)
      .bindImpl[ReadingStore, TimescaleReadingStore]
      .bindProvider[ReadingStore, ScrapeStore](identity)
      .bindSingleton[ScrapeService]
      .bindSingleton[PlatformServer]
      .onStart(_.start())
      .beforeShutdown(_.close())
      .onShutdown(_.close())
