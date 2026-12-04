package com.worxbend.chillmate.platform.domain

import java.net.URI
import java.net.URISyntaxException

object MetricsUrl:
  private val fast = "^http://[^/?#@\\s]+/metrics$".r
  private val dnsLabel = "^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$".r

  def accept(raw: String): Option[String] =
    if !fast.matches(raw) then None
    else
      try
        val uri = new URI(raw)
        if isValidUri(uri) then Some(raw) else None
      catch case _: URISyntaxException => None

  private def isValidUri(uri: URI): Boolean =
    isHttpScheme(uri) &&
      Option(uri.getRawUserInfo).isEmpty &&
      uri.getPath == "/metrics" &&
      Option(uri.getRawQuery).isEmpty &&
      Option(uri.getRawFragment).isEmpty &&
      isAllowedHost(uri) &&
      isValidPort(uri.getPort)

  private def isHttpScheme(uri: URI): Boolean = uri.getScheme == "http"

  private def isValidPort(value: Int): Boolean = value == -1 || (value >= 1 && value <= 65535)

  private def isAllowedHost(uri: URI): Boolean =
    val authority = Option(uri.getRawAuthority)
    val name = Option(uri.getHost).filter(_.nonEmpty)
    (authority, name) match
      case (Some(raw), Some(_)) if raw.startsWith("[") => isIpv6Authority(raw)
      case (Some(_), Some(hostName)) if hostName.forall(char => char.isDigit || char == '.') =>
        isIpv4(hostName)
      case (Some(_), Some(hostName)) => isDnsName(hostName)
      case _                          => false

  private def isIpv6Authority(authority: String): Boolean =
    val end = authority.indexOf(']')
    end > 1 &&
      authority.substring(1, end).forall(char => char.isDigit || "abcdefABCDEF:.".contains(char)) &&
      (end == authority.length - 1 || isPortSuffix(authority.substring(end + 1)))

  private def isPortSuffix(rest: String): Boolean =
    rest.startsWith(":") && rest.length > 1 && rest.substring(1).forall(_.isDigit)

  private def isIpv4(name: String): Boolean =
    val parts = name.split("\\.", -1)
    parts.length == 4 && parts.forall { part =>
      part.nonEmpty && part.forall(_.isDigit) && part.toInt >= 0 && part.toInt <= 255
    }

  private def isDnsName(name: String): Boolean =
    name.length <= 253 && name.split("\\.", -1).forall(label => dnsLabel.matches(label))
