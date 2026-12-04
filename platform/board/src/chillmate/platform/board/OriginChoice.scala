package chillmate.platform.board

object OriginChoice:
  val DefaultOrigin: String = "http://127.0.0.1:8080"
  val BadOrigin: String = "The platform origin must be an http URL."

  def pick(args: Array[String]): String =
    if args.isEmpty then DefaultOrigin else args(0)

  def parse(raw: String): Either[String, String] =
    val trimmed = raw.trim.stripSuffix("/")
    if valid(trimmed) then Right(trimmed) else Left(BadOrigin)

  private def valid(raw: String): Boolean =
    val scheme = schemeOf(raw)
    scheme.nonEmpty &&
      raw.length > scheme.length &&
      !raw.contains('@') &&
      !raw.contains('?') &&
      !raw.contains('#') &&
      !raw.exists(_.isWhitespace)

  private def schemeOf(raw: String): String =
    if raw.startsWith("https://") then "https://"
    else if raw.startsWith("http://") then "http://"
    else ""
