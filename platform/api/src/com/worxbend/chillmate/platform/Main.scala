package com.worxbend.chillmate.platform

import com.worxbend.chillmate.platform.config.AppConfig
import com.worxbend.chillmate.platform.config.DatabaseConfig
import com.worxbend.chillmate.platform.domain.SecureIds
import com.worxbend.chillmate.platform.http.PlatformServer
import com.worxbend.chillmate.platform.scrape.MetricsRead

import java.time.Clock
import org.postgresql.ds.PGSimpleDataSource

object Main:
  def main(args: Array[String]): Unit =
    val config = AppConfig.load(sys.env)
    val source = dataSource(config.database)
    val client = MetricsRead.sync()
    // design.run closes the session when the body returns. The join stays inside it.
    ApiDesign
      .design(config.server, Clock.systemUTC(), new SecureIds, source, client)
      .run[PlatformServer, Unit] { server =>
        val hook = new Thread(() => server.close())
        Runtime.getRuntime.addShutdownHook(hook)
        try Thread.currentThread().join()
        finally
          Runtime.getRuntime.removeShutdownHook(hook)
          server.close()
      }

  private def dataSource(database: DatabaseConfig): PGSimpleDataSource =
    val source = new PGSimpleDataSource()
    source.setServerNames(Array(database.host))
    source.setPortNumbers(Array(database.port))
    source.setDatabaseName(database.name)
    source.setUser(database.user)
    source.setPassword(database.password)
    source
