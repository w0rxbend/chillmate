package com.worxbend.chillmate.platform.domain

import java.net.URI
import java.net.URISyntaxException

/** A validated HTTP metrics URL with path /metrics and no userinfo, query, or fragment. */
opaque type MetricsUrl <: String = String

object MetricsUrl:
  val MaxLength: Int = 2048
  private val UrlShape = "^http://[^/?#@\\s]+/metrics$".r
  private val dnsLabel = "^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$".r

  def accept(raw: String): Option[MetricsUrl] =
    if raw == null || raw.length > MaxLength || !UrlShape.matches(raw) then None
    else
      try
        val uri = new URI(raw)
        if isValidUri(uri) then Some(raw) else None
      catch case _: URISyntaxException => None

  /** For a URL this service validated before, such as a stored hub row. */
  def trusted(raw: String): MetricsUrl =
    accept(raw).getOrElse(throw IllegalArgumentException("Invalid MetricsUrl."))

  given Ordering[MetricsUrl] = Ordering.String

  extension (url: MetricsUrl) def value: String = url

  private def isValidUri(uri: URI): Boolean =
    hasMetricsLocation(uri) && hasNoExtras(uri) && hasValidEndpoint(uri)

  private def hasMetricsLocation(uri: URI): Boolean =
    uri.getScheme == "http" && uri.getPath == "/metrics"

  private def hasNoExtras(uri: URI): Boolean =
    Option(uri.getRawUserInfo).isEmpty &&
      Option(uri.getRawQuery).isEmpty &&
      Option(uri.getRawFragment).isEmpty

  private def hasValidEndpoint(uri: URI): Boolean =
    isAllowedHost(uri) && isValidPort(uri.getPort)

  private def isValidPort(value: Int): Boolean = value == -1 || (value >= 1 && value <= 65535)

  private def isAllowedHost(uri: URI): Boolean =
    val authority = Option(uri.getRawAuthority)
    val name = Option(uri.getHost).filter(_.nonEmpty)
    (authority, name) match
      case (Some(raw), Some(_)) if raw.startsWith("[") => isIpv6Authority(raw)
      case (Some(raw), Some(hostName)) =>
        hasValidAuthoritySuffix(raw, hostName) &&
          (if hostName.forall(char => isAsciiDigit(char) || char == '.') then isIpv4(hostName) else isDnsName(hostName))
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
      literal.forall(char => isAsciiDigit(char) || "abcdefABCDEF:.".contains(char)) &&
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
    isDecimalOctetSyntax(part) && part.toIntOption.exists(_ <= 255)

  private def isDecimalOctetSyntax(part: String): Boolean =
    val hasDigits = part.nonEmpty && part.length <= 3 && part.forall(isAsciiDigit)
    hasDigits && (part.length == 1 || part.charAt(0) != '0')

  private def isAsciiDigit(char: Char): Boolean = char >= '0' && char <= '9'

  private def isDnsName(name: String): Boolean =
    name.length <= 253 && name.split("\\.", -1).forall(label => dnsLabel.matches(label))
