package com.worxbend.chillmate.platform.config

final case class DatabaseConfig(host: String, port: Int, name: String, user: String, password: String):
  override def toString: String = s"DatabaseConfig($host, $port, $name, $user, <redacted>)"
