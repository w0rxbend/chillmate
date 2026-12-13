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

  test("all settings can be overridden from environment variables") {
    val env = Map(
      "CHILLMATE_LISTEN_PORT" -> "9090",
      "CHILLMATE_DB_HOST" -> "timescale.internal",
      "CHILLMATE_DB_PORT" -> "5433",
      "CHILLMATE_DB_NAME" -> "telemetry",
      "CHILLMATE_DB_USER" -> "ingestor",
      "CHILLMATE_DB_PASSWORD" -> "top-secret",
    )
    val config = AppConfig.load(env)
    assert(config.server == ServerConfig(9090))
    assert(config.database == DatabaseConfig("timescale.internal", 5433, "telemetry", "ingestor", "top-secret"))
  }

  test("empty strings fail for password and fall back to defaults for optional settings") {
    assert(startFailure(Map("CHILLMATE_DB_PASSWORD" -> "")) == Some("CHILLMATE_DB_PASSWORD is required."))
    val env = Map(
      "CHILLMATE_LISTEN_PORT" -> "",
      "CHILLMATE_DB_HOST" -> "",
      "CHILLMATE_DB_PORT" -> "",
      "CHILLMATE_DB_NAME" -> "",
      "CHILLMATE_DB_USER" -> "",
      "CHILLMATE_DB_PASSWORD" -> "secret",
    )
    val config = AppConfig.load(env)
    assert(config.server == ServerConfig(8080))
    assert(config.database == DatabaseConfig("127.0.0.1", 5432, "chillmate", "chillmate", "secret"))
  }

  test("a port that is not an integer fails start and names the variable") {
    assert(startFailure(Password + ("CHILLMATE_DB_PORT" -> "54x2")) == Some("CHILLMATE_DB_PORT must be an integer."))
    assert(
      startFailure(Password + ("CHILLMATE_LISTEN_PORT" -> "abc")) == Some("CHILLMATE_LISTEN_PORT must be an integer.")
    )
    assert(
      startFailure(Password + ("CHILLMATE_LISTEN_PORT" -> "999999999999")) ==
        Some("CHILLMATE_LISTEN_PORT must be an integer.")
    )
  }

  test("listen port accepts 0 through 65535 and rejects values outside that range") {
    assert(AppConfig.load(Password + ("CHILLMATE_LISTEN_PORT" -> "0")).server == ServerConfig(0))
    assert(AppConfig.load(Password + ("CHILLMATE_LISTEN_PORT" -> "65535")).server == ServerConfig(65535))
    assert(
      startFailure(Password + ("CHILLMATE_LISTEN_PORT" -> "-1")) ==
        Some("CHILLMATE_LISTEN_PORT must be between 0 and 65535.")
    )
    assert(
      startFailure(Password + ("CHILLMATE_LISTEN_PORT" -> "65536")) ==
        Some("CHILLMATE_LISTEN_PORT must be between 0 and 65535.")
    )
  }

  test("database port accepts 1 through 65535 and rejects 0 or values outside that range") {
    assert(AppConfig.load(Password + ("CHILLMATE_DB_PORT" -> "1")).database.port == 1)
    assert(AppConfig.load(Password + ("CHILLMATE_DB_PORT" -> "65535")).database.port == 65535)
    assert(
      startFailure(Password + ("CHILLMATE_DB_PORT" -> "0")) ==
        Some("CHILLMATE_DB_PORT must be between 1 and 65535.")
    )
    assert(
      startFailure(Password + ("CHILLMATE_DB_PORT" -> "-1")) ==
        Some("CHILLMATE_DB_PORT must be between 1 and 65535.")
    )
    assert(
      startFailure(Password + ("CHILLMATE_DB_PORT" -> "65536")) ==
        Some("CHILLMATE_DB_PORT must be between 1 and 65535.")
    )
  }

  test("the database password does not appear in the config text") {
    assert(!AppConfig.load(Password).toString.contains("secret"))
  }

  test("AppConfig.parse returns typed ConfigError values matching load messages") {
    assert(AppConfig.parse(Map.empty) == Left(ConfigError.MissingRequired("CHILLMATE_DB_PASSWORD")))
    assert(
      AppConfig.parse(Password + ("CHILLMATE_LISTEN_PORT" -> "abc")) ==
        Left(ConfigError.InvalidInteger("CHILLMATE_LISTEN_PORT"))
    )
    assert(
      AppConfig.parse(Password + ("CHILLMATE_DB_PORT" -> "0")) ==
        Left(ConfigError.OutOfRange("CHILLMATE_DB_PORT", 1, 65535))
    )
    assert(AppConfig.parse(Password) == Right(AppConfig.load(Password)))
  }

  test("ServerConfig and DatabaseConfig enforce port bounds and non-empty fields") {
    assert(ServerConfig(0).listenPort == 0)
    assert(ServerConfig(65535).listenPort == 65535)
    val _ = intercept[IllegalArgumentException](ServerConfig(-1))
    val _ = intercept[IllegalArgumentException](ServerConfig(65536))

    assert(DatabaseConfig("localhost", 1, "db", "user", "pw").port == 1)
    assert(DatabaseConfig("localhost", 65535, "db", "user", "pw").port == 65535)
    val _ = intercept[IllegalArgumentException](DatabaseConfig("localhost", 0, "db", "user", "pw"))
    val _ = intercept[IllegalArgumentException](DatabaseConfig("localhost", 65536, "db", "user", "pw"))
    val _ = intercept[IllegalArgumentException](DatabaseConfig("", 5432, "db", "user", "pw"))
    val _ = intercept[IllegalArgumentException](DatabaseConfig("localhost", 5432, "", "user", "pw"))
    val _ = intercept[IllegalArgumentException](DatabaseConfig("localhost", 5432, "db", "", "pw"))
    val _ = intercept[IllegalArgumentException](DatabaseConfig("localhost", 5432, "db", "user", ""))
  }

  private def startFailure(env: Map[String, String]): Option[String] =
    try
      val _ = AppConfig.load(env)
      None
    catch case failure: IllegalStateException => Some(failure.getMessage)
