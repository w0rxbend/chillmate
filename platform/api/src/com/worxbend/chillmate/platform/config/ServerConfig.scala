package com.worxbend.chillmate.platform.config

final case class ServerConfig(listenPort: Int):
  require(
    listenPort >= 0 && listenPort <= 65535,
    s"listenPort must be between 0 and 65535, got $listenPort.",
  )
