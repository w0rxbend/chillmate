package com.worxbend.chillmate.platform.config

enum ConfigError(val name: String, val message: String):
  case MissingRequired(override val name: String) extends ConfigError(name, s"$name is required.")
  case InvalidInteger(override val name: String) extends ConfigError(name, s"$name must be an integer.")
  case OutOfRange(override val name: String, min: Int, max: Int)
      extends ConfigError(name, s"$name must be between $min and $max.")

final case class AppConfig(server: ServerConfig, database: DatabaseConfig)

object AppConfig:
  val DefaultListenPort: Int = 8080
  val DefaultDbHost: String = "127.0.0.1"
  val DefaultDbPort: Int = 5432
  val DefaultDbName: String = "chillmate"
  val DefaultDbUser: String = "chillmate"
  private val MinListenPort: Int = 0
  private val MinDbPort: Int = 1
  private val MaxPort: Int = 65535

  /** Parses every setting into a typed result without throwing. */
  def parse(env: Map[String, String]): Either[ConfigError, AppConfig] =
    val reader = EnvReader(env)
    for
      password <- reader.required("CHILLMATE_DB_PASSWORD")
      listenPort <- reader.port("CHILLMATE_LISTEN_PORT", DefaultListenPort, MinListenPort, MaxPort)
      dbPort <- reader.port("CHILLMATE_DB_PORT", DefaultDbPort, MinDbPort, MaxPort)
    yield
      val server = ServerConfig(listenPort)
      val database = DatabaseConfig(
        reader.text("CHILLMATE_DB_HOST", DefaultDbHost),
        dbPort,
        reader.text("CHILLMATE_DB_NAME", DefaultDbName),
        reader.text("CHILLMATE_DB_USER", DefaultDbUser),
        password,
      )
      AppConfig(server, database)

  /** Reads every setting once. A bad value fails start with a message that names the variable. */
  def load(env: Map[String, String]): AppConfig =
    parse(env) match
      case Right(config) => config
      case Left(error)   => throw IllegalStateException(error.message)

  private final class EnvReader(env: Map[String, String]):
    def required(name: String): Either[ConfigError, String] =
      present(name).toRight(ConfigError.MissingRequired(name))

    def text(name: String, fallback: String): String = present(name).getOrElse(fallback)

    def port(name: String, fallback: Int, min: Int, max: Int): Either[ConfigError, Int] =
      int(name, fallback).flatMap { parsed =>
        if parsed < min || parsed > max then Left(ConfigError.OutOfRange(name, min, max))
        else Right(parsed)
      }

    private def int(name: String, fallback: Int): Either[ConfigError, Int] =
      present(name) match
        case None      => Right(fallback)
        case Some(raw) => raw.toIntOption.toRight(ConfigError.InvalidInteger(name))

    private def present(name: String): Option[String] = env.get(name).filter(_.nonEmpty)
