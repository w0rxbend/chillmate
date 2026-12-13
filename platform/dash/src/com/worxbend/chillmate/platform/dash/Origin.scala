package com.worxbend.chillmate.platform.dash

import java.net.URI
import java.net.URISyntaxException

/** The platform base URL: http or https, no user info, no path, no query, no fragment, no trailing slash. */
opaque type Origin = String

object Origin:
  val MaxLength: Int = 2048
  private val MinPort: Int = 1
  private val MaxPort: Int = 65535
  private val dnsLabel = "^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$".r

  def parse(raw: String): Option[Origin] =
    Option(raw)
      .filter(value => value.length <= MaxLength && !value.exists(_.isControl))
      .map(value => stripTrailingSlashes(value.trim))
      .filter(valid)

  given Ordering[Origin] = Ordering.String

  extension (origin: Origin) def value: String = origin

  private def stripTrailingSlashes(text: String): String =
    val lastNonSlash = text.lastIndexWhere(_ != '/')
    if lastNonSlash < 0 then ""
    else if lastNonSlash == text.length - 1 then text
    else text.substring(0, lastNonSlash + 1)

  private def valid(raw: String): Boolean =
    if raw.isEmpty || raw.exists(_.isWhitespace) then false
    else
      try validUri(new URI(raw))
      catch case _: URISyntaxException => false

  private def validUri(uri: URI): Boolean =
    isAllowedScheme(uri) &&
      hasNoExtraComponents(uri) &&
      isAllowedAuthority(uri)

  private def hasNoExtraComponents(uri: URI): Boolean =
    Option(uri.getRawUserInfo).isEmpty &&
      hasEmptyPath(uri) &&
      Option(uri.getRawQuery).isEmpty &&
      Option(uri.getRawFragment).isEmpty

  private def isAllowedAuthority(uri: URI): Boolean =
    isAllowedHost(uri) && isValidPort(uri.getPort)

  private def isAllowedScheme(uri: URI): Boolean =
    Option(uri.getScheme).exists(scheme => scheme == "http" || scheme == "https")

  private def hasEmptyPath(uri: URI): Boolean =
    Option(uri.getRawPath).exists(_.isEmpty)

  private def isValidPort(port: Int): Boolean =
    port == -1 || (port >= MinPort && port <= MaxPort)

  private def isAllowedHost(uri: URI): Boolean =
    val authority = Option(uri.getRawAuthority)
    val host = Option(uri.getHost).filter(_.nonEmpty)
    (authority, host) match
      case (Some(raw), Some(_)) if raw.startsWith("[") => isIpv6Authority(raw)
      case (Some(raw), Some(hostName)) =>
        hasValidAuthoritySuffix(raw, hostName) &&
          (if hostName.forall(ch => isAsciiDigit(ch) || ch == '.') then isIpv4(hostName) else isDnsName(hostName))
      case _ => false

  private def hasValidAuthoritySuffix(authority: String, hostName: String): Boolean =
    authority.startsWith(hostName) && {
      val rest = authority.substring(hostName.length)
      rest.isEmpty || isPortSuffix(rest)
    }

  private def isIpv6Authority(authority: String): Boolean =
    val end = authority.indexOf(']')
    if end <= 1 then false
    else
      val literal = authority.substring(1, end)
      literal.forall(ch => isAsciiDigit(ch) || "abcdefABCDEF:.".contains(ch)) &&
        hasValidEmbeddedIpv4(literal) &&
        (end == authority.length - 1 || isPortSuffix(authority.substring(end + 1)))

  private def hasValidEmbeddedIpv4(literal: String): Boolean =
    val firstDot = literal.indexOf('.')
    if firstDot < 0 then true
    else
      val lastColon = literal.lastIndexOf(':')
      lastColon >= 0 && firstDot > lastColon && isIpv4(literal.substring(lastColon + 1))

  private def isPortSuffix(rest: String): Boolean =
    rest.startsWith(":") && rest.length > 1 && rest.substring(1).forall(isAsciiDigit)

  private def isIpv4(name: String): Boolean =
    val parts = name.split("\\.", -1)
    parts.length == 4 && parts.forall(isIpv4Octet)

  private def isIpv4Octet(part: String): Boolean =
    isOctetDigits(part) &&
      hasNoLeadingZero(part) &&
      part.toIntOption.exists(_ <= 255)

  private def isOctetDigits(part: String): Boolean =
    part.nonEmpty && part.length <= 3 && part.forall(isAsciiDigit)

  private def hasNoLeadingZero(part: String): Boolean =
    part.length == 1 || part.charAt(0) != '0'

  private def isAsciiDigit(ch: Char): Boolean = ch >= '0' && ch <= '9'

  private def isDnsName(name: String): Boolean =
    name.length <= 253 && name.split("\\.", -1).forall(label => dnsLabel.matches(label))
