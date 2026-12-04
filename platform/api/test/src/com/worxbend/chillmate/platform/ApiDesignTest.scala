package com.worxbend.chillmate.platform

import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.http.PlatformServer
import com.worxbend.chillmate.platform.scrape.MetricsRead

import org.postgresql.ds.PGSimpleDataSource
import scala.util.Try
import wvlet.uni.test.UniTest

/** Builds the production Design, so a broken binding fails here and not at process start. */
class ApiDesignTest extends UniTest:
  test("the production design starts the server on a free port and stops it on session end") {
    val unconnected = new PGSimpleDataSource()
    val design = ApiDesign.design(ServerConfig(0), ApiFixture.clock, new SequenceIds, unconnected, MetricsRead.sync())
    val started = design.run[PlatformServer, PlatformServer] { server =>
      assert(server.localPort > 0)
      server
    }
    assert(Try(started.localPort).isFailure)
  }
