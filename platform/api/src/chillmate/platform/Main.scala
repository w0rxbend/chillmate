package chillmate.platform

import chillmate.platform.domain.SecureIds
import chillmate.platform.http.PlatformServer
import chillmate.platform.scrape.HubMetricsScraper
import chillmate.platform.scrape.ScrapeConfig

import java.time.Clock
import org.postgresql.ds.PGSimpleDataSource

object Main:
  def main(args: Array[String]): Unit =
    val password = required("CHILLMATE_DB_PASSWORD")
    val config = ScrapeConfig(intEnv("CHILLMATE_LISTEN_PORT", 8080))
    val source = dataSource(password)
    val client = HubMetricsScraper.syncClient()
    // design.run closes the session when the body returns. The join stays inside it.
    ApiDesign
      .design(config, Clock.systemUTC(), new SecureIds, source, client)
      .run[PlatformServer, Unit] { server =>
        val hook = new Thread(() => server.close())
        Runtime.getRuntime.addShutdownHook(hook)
        try Thread.currentThread().join()
        finally
          Runtime.getRuntime.removeShutdownHook(hook)
          server.close()
      }

  private def required(name: String): String =
    sys.env.get(name) match
      case Some(value) if value.nonEmpty => value
      case _                              => throw IllegalStateException(s"$name is required.")

  private def textEnv(name: String, fallback: String): String =
    sys.env.get(name) match
      case Some(value) if value.nonEmpty => value
      case _                              => fallback

  private def intEnv(name: String, fallback: Int): Int =
    sys.env.get(name) match
      case Some(value) if value.nonEmpty => Integer.parseInt(value)
      case _                              => fallback

  private def dataSource(password: String): PGSimpleDataSource =
    val source = new PGSimpleDataSource()
    source.setServerNames(Array(textEnv("CHILLMATE_DB_HOST", "127.0.0.1")))
    source.setPortNumbers(Array(intEnv("CHILLMATE_DB_PORT", 5432)))
    source.setDatabaseName(textEnv("CHILLMATE_DB_NAME", "chillmate"))
    source.setUser(textEnv("CHILLMATE_DB_USER", "chillmate"))
    source.setPassword(password)
    source
