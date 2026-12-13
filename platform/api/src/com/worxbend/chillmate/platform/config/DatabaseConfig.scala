package com.worxbend.chillmate.platform.config

final case class DatabaseConfig(host: String, port: Int, name: String, user: String, password: String):
  require(host.nonEmpty, "Database host must be non-empty.")
  require(port >= 1 && port <= 65535, s"Database port must be between 1 and 65535, got $port.")
  require(name.nonEmpty, "Database name must be non-empty.")
  require(user.nonEmpty, "Database user must be non-empty.")
  require(password.nonEmpty, "Database password must be non-empty.")

  override def toString: String = s"DatabaseConfig($host, $port, $name, $user, <redacted>)"
