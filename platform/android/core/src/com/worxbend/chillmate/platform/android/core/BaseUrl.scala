package com.worxbend.chillmate.platform.android.core

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import scala.util.control.NonFatal
import scala.util.matching.Regex

/** The server the app reads: scheme, host, optional port and path prefix, no trailing slash. */
opaque type BaseUrl = String

object BaseUrl:
  /** The Android emulator's alias for the host computer's 127.0.0.1, where the dashboard listens. */
  val Default: BaseUrl = "http://10.0.2.2:5175"

  private val MaxPort: Int = 65535

  /** http or https followed by : or /, as in http:/pc or http//pc, a slip in typing :// */
  private val SchemeSlip: Regex = "(?i)https?[:/].*".r

  /** What a person typed, trimmed. A missing scheme means http, but a mistyped one is refused,
    * so http:/pc is not read as a host named http. The API's /v1 and what follows it are left out.
    * An IPv4 address written as IPv6, such as [::ffff:127.0.0.1], becomes plain IPv4:
    * Android's HTTP client fails on the IPv6 form.
    */
  def parse(raw: String): Either[String, BaseUrl] =
    val typed = Option(raw).getOrElse("").trim
    if typed.isEmpty then Left("Enter the server address.")
    else if typed.exists(Character.isWhitespace) then Left("The address cannot contain spaces.")
    else if !typed.contains("://") && SchemeSlip.matches(typed) then Left("Write the address as http://host:port.")
    else
      val withScheme = if typed.contains("://") then typed else s"http://$typed"
      try fromUri(URI(withScheme))
      catch case _: URISyntaxException => Left(Example)

  private val Example: String = "Use an address like http://192.168.1.20:5175."

  /** The path up to a /v1 segment, as when an API link such as http://pc:5175/v1/hubs is pasted. */
  private def withoutApi(path: String): String =
    val segments = path.split('/').toVector
    segments.indexOf("v1") match
      case -1 => path
      case at => segments.take(at).mkString("/")

  private def fromUri(uri: URI): Either[String, BaseUrl] =
    val scheme = Option(uri.getScheme).map(_.toLowerCase(Locale.ROOT))
    if !scheme.exists(s => s == "http" || s == "https") then Left("The address must start with http:// or https://.")
    else if uri.getHost == null || uri.getHost.isEmpty then Left(Example)
    else if uri.getRawUserInfo != null then Left("The address cannot hold a user name.")
    else if uri.getRawQuery != null || uri.getRawFragment != null then Left("Leave out ? and # parts.")
    else if uri.getPort == 0 || uri.getPort > MaxPort then Left("The port must be between 1 and 65535.")
    else
      val port = if uri.getPort < 0 then "" else s":${uri.getPort}"
      val path = withoutApi(Option(uri.getRawPath).getOrElse("")).reverse.dropWhile(_ == '/').reverse
      Right(s"${scheme.getOrElse("http")}://${plainHost(uri.getHost.toLowerCase(Locale.ROOT))}$port$path")

  extension (url: BaseUrl)
    def value: String = url

    /** The host part, such as 10.0.2.2 or [::1]. */
    def host: String = Option(URI(url).getHost).getOrElse("")

    /** The port written in the address. None when it was left out, so http means 80. */
    def port: Option[Int] = Some(URI(url).getPort).filter(_ > 0)

    /** True for this phone's own loopback, which needs no local network permission. */
    def isLoopback: Boolean = loopbackHost(host)

  private val Octet: String = "(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])"
  private val LoopbackV4: Regex = s"127\\.$Octet\\.$Octet\\.$Octet".r

  /** 127.0.0.0/8 written in full, an IPv6 literal for ::1 in any form (::ffff:127.0.0.1 included),
    * or localhost and its subdomains with or without a final dot. A name that only starts with 127. is not.
    */
  private def loopbackHost(host: String): Boolean =
    val name = host.toLowerCase(Locale.ROOT)
    if LoopbackV4.matches(name) then true
    else if isBracketed(name) then literal(name).exists(_.isLoopbackAddress)
    else
      val bare = name.stripSuffix(".")
      bare == "localhost" || bare.endsWith(".localhost")

  private def isBracketed(host: String): Boolean = host.startsWith("[") && host.endsWith("]")

  /** The address in a bracketed IPv6 literal. A literal is parsed, never looked up, so this sends nothing. */
  private def literal(host: String): Option[InetAddress] =
    try Some(InetAddress.getByName(host.substring(1, host.length - 1)))
    catch case NonFatal(_) => None

  /** [::ffff:a.b.c.d] as a.b.c.d; every other host as it is. */
  private def plainHost(host: String): String =
    if !isBracketed(host) then host
    else
      literal(host) match
        case Some(v4: Inet4Address) => v4.getHostAddress
        case _                      => host
