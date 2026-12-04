package com.worxbend.chillmate.platform.dash

/** The platform base URL: http or https, no user info, no query, no fragment, no trailing slash. */
opaque type Origin = String

object Origin:
  def parse(raw: String): Option[Origin] =
    val trimmed = raw.trim.stripSuffix("/")
    Option.when(valid(trimmed))(trimmed)

  extension (origin: Origin) def value: String = origin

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
