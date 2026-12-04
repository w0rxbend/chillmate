package chillmate.platform

import chillmate.platform.domain.IdSource
import chillmate.platform.http.PlatformServer
import chillmate.platform.parse.ExpositionParser
import chillmate.platform.parse.PrometheusTextParser
import chillmate.platform.scrape.HubMetricsScraper
import chillmate.platform.scrape.MetricsFetcher
import chillmate.platform.scrape.ScrapeConfig
import chillmate.platform.store.ReadingStore
import chillmate.platform.store.TimescaleReadingStore

import java.time.Clock
import javax.sql.DataSource
import wvlet.uni.design.Design
import wvlet.uni.http.HttpSyncClient

object ApiDesign:
  def design(
      config: ScrapeConfig,
      clock: Clock,
      ids: IdSource,
      dataSource: DataSource,
      syncClient: HttpSyncClient
  ): Design =
    Design.newDesign
      .bindInstance[ScrapeConfig](config)
      .bindInstance[Clock](clock)
      .bindInstance[IdSource](ids)
      .bindInstance[DataSource](dataSource)
      .bindInstance[HttpSyncClient](syncClient)
      .onShutdown(_.close())
      .bindImpl[ExpositionParser, PrometheusTextParser]
      .bindImpl[MetricsFetcher, HubMetricsScraper]
      .onShutdown(_.close())
      .bindImpl[ReadingStore, TimescaleReadingStore]
      .bindSingleton[PlatformServer]
      .onStart(_.start())
      .onShutdown(_.close())
