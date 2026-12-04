package com.worxbend.chillmate.platform.config

final case class AppConfig(server: ServerConfig, database: DatabaseConfig)

object AppConfig:
  val DefaultListenPort: Int = 8080
  val DefaultDbHost: String = "127.0.0.1"
  val DefaultDbPort: Int = 5432
  val DefaultDbName: String = "chillmate"
  val DefaultDbUser: String = "chillmate"

  /** Reads every setting once. A bad value fails start with a message that names the variable. */
  def load(env: Map[String, String]): AppConfig =
    val reader = EnvReader(env)
    val password = reader.required("CHILLMATE_DB_PASSWORD")
    val server = ServerConfig(reader.int("CHILLMATE_LISTEN_PORT", DefaultListenPort))
    val database = DatabaseConfig(
      reader.text("CHILLMATE_DB_HOST", DefaultDbHost),
      reader.int("CHILLMATE_DB_PORT", DefaultDbPort),
      reader.text("CHILLMATE_DB_NAME", DefaultDbName),
      reader.text("CHILLMATE_DB_USER", DefaultDbUser),
      password,
    )
    AppConfig(server, database)

  private final class EnvReader(env: Map[String, String]):
    def required(name: String): String =
      present(name).getOrElse(throw IllegalStateException(s"$name is required."))

    def text(name: String, fallback: String): String = present(name).getOrElse(fallback)

    def int(name: String, fallback: Int): Int =
      present(name) match
        case None => fallback
        case Some(raw) =>
          raw.toIntOption.getOrElse(throw IllegalStateException(s"$name must be an integer."))

    private def present(name: String): Option[String] = env.get(name).filter(_.nonEmpty)
