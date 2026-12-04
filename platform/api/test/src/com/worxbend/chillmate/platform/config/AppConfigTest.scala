package com.worxbend.chillmate.platform.config

import wvlet.uni.test.UniTest

class AppConfigTest extends UniTest:
  private val Password = Map("CHILLMATE_DB_PASSWORD" -> "secret")

  test("only the password is required; every other setting has a default") {
    val config = AppConfig.load(Password)
    assert(config.server == ServerConfig(8080))
    assert(config.database == DatabaseConfig("127.0.0.1", 5432, "chillmate", "chillmate", "secret"))
  }

  test("a missing password fails start and names the variable") {
    assert(startFailure(Map.empty) == Some("CHILLMATE_DB_PASSWORD is required."))
  }

  test("a port that is not an integer fails start and names the variable") {
    assert(startFailure(Password + ("CHILLMATE_DB_PORT" -> "54x2")) == Some("CHILLMATE_DB_PORT must be an integer."))
  }

  test("the database password does not appear in the config text") {
    assert(!AppConfig.load(Password).toString.contains("secret"))
  }

  private def startFailure(env: Map[String, String]): Option[String] =
    try
      AppConfig.load(env)
      None
    catch case failure: IllegalStateException => Some(failure.getMessage)
