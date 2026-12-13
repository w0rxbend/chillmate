package com.worxbend.chillmate.platform.dash

import java.net.URI
import java.net.URISyntaxException

/** The platform base URL: http or https, no user info, no path, no query, no fragment, no trailing slash. */
opaque type Origin = String

object Origin:
  private val MinPort: Int = 1
  private val MaxPort: Int = 65535

  def parse(raw: String): Option[Origin] =
    if raw == null || raw.exists(_.isControl) then None
    else
      val normalized = stripTrailingSlashes(raw.trim)
      Option.when(valid(normalized))(normalized)

  extension (origin: Origin) def value: String = origin

  private def stripTrailingSlashes(text: String): String =
    var end = text.length
    while end > 0 && text.charAt(end - 1) == '/' do end -= 1
    if end == text.length then text else text.substring(0, end)

  private def valid(raw: String): Boolean =
    if raw.isEmpty || raw.exists(ch => ch.isControl || ch.isWhitespace) then false
    else
      try validUri(new URI(raw))
      catch case _: URISyntaxException => false

  private def validUri(uri: URI): Boolean =
    val scheme = uri.getScheme
    val host = uri.getHost
    val authority = uri.getRawAuthority
    val port = uri.getPort
    val path = uri.getRawPath
    (scheme == "http" || scheme == "https") &&
    host != null && host.nonEmpty &&
    authority != null && !authority.endsWith(":") &&
    (port == -1 || (port >= MinPort && port <= MaxPort)) &&
    uri.getRawUserInfo == null &&
    path != null && path.isEmpty &&
    uri.getRawQuery == null &&
    uri.getRawFragment == null
