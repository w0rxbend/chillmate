package com.worxbend.chillmate.platform.android.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import scala.annotation.tailrec
import scala.util.control.NonFatal

/** Reads one URL and gives its body, or why it could not. */
type Fetch = String => Either[LoadFailure, String]

object Fetch:
  /** Asks only while wanted() holds. After that each request is Cancelled without going out,
    * so a load that is no longer wanted stops at its next page or slice.
    */
  def whileWanted(fetch: Fetch, wanted: () => Boolean): Fetch =
    url => if wanted() then fetch(url) else Left(LoadFailure.Cancelled)

/** GET over java.net, which Android and the JVM both have. This is the only request the app makes.
  * Each request has a whole-request deadline, totalMillis, as well as the connect and read timeouts.
  * A server that keeps sending a byte now and then never trips the read timeout, but it trips this.
  */
final class HttpGet(connectTimeoutMillis: Int, readTimeoutMillis: Int, totalMillis: Int, maxBodyBytes: Int):
  private val HttpOk: Int = 200
  private val MaxErrorBytes: Int = 65536

  val fetch: Fetch = url => get(url)

  private def get(url: String): Either[LoadFailure, String] =
    val expired = AtomicBoolean(false)
    try
      URI(url).toURL.openConnection() match
        case connection: HttpURLConnection => timed(connection, expired)
        case _                             => Left(LoadFailure.BadAddress)
    catch
      case NonFatal(_) if expired.get                                               => Left(LoadFailure.TimedOut)
      case _: SocketTimeoutException                                                => Left(LoadFailure.TimedOut)
      case _: UnknownHostException | _: ConnectException | _: NoRouteToHostException => Left(LoadFailure.Unreachable)
      case _: IOException                                                           => Left(LoadFailure.Unreachable)
      case _: IllegalArgumentException | _: java.net.URISyntaxException             => Left(LoadFailure.BadAddress)

  /** The exchange, cut off at the deadline: a watchdog disconnects, which ends a read blocked in the
    * headers on the JVM and anywhere on Android, and the body loop checks the clock between reads.
    */
  private def timed(connection: HttpURLConnection, expired: AtomicBoolean): Either[LoadFailure, String] =
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalMillis.toLong)
    val stop: Runnable = () =>
      expired.set(true)
      connection.disconnect()
    val watchdog = HttpGet.Watchdog.schedule(stop, totalMillis.toLong, TimeUnit.MILLISECONDS)
    try
      val outcome = exchange(connection, deadline)
      if outcome.isLeft && expired.get then Left(LoadFailure.TimedOut) else outcome
    finally
      val _ = watchdog.cancel(false)

  private def exchange(connection: HttpURLConnection, deadline: Long): Either[LoadFailure, String] =
    try
      connection.setRequestMethod("GET")
      connection.setConnectTimeout(connectTimeoutMillis)
      connection.setReadTimeout(readTimeoutMillis)
      connection.setUseCaches(false)
      connection.setRequestProperty("Accept", "application/json")
      val status = connection.getResponseCode
      if status == HttpOk then read(connection.getInputStream, maxBodyBytes, deadline)
      else
        Option(connection.getErrorStream).map(read(_, MaxErrorBytes, deadline)) match
          case Some(Left(LoadFailure.TimedOut)) => Left(LoadFailure.TimedOut)
          case body                             => Left(HttpGet.failureOf(status, body.flatMap(_.toOption).getOrElse("")))
    finally connection.disconnect()

  /** The body as UTF-8. TooLarge past limit bytes, TimedOut once the deadline passes. */
  private def read(stream: InputStream, limit: Int, deadline: Long): Either[LoadFailure, String] =
    try
      val out = ByteArrayOutputStream()
      val buffer = new Array[Byte](16384)
      @tailrec
      def loop(total: Int): Either[LoadFailure, String] =
        if total > limit then Left(LoadFailure.TooLarge)
        else if System.nanoTime() - deadline >= 0L then Left(LoadFailure.TimedOut)
        else
          val count = stream.read(buffer)
          if count < 0 then Right(String(out.toByteArray, StandardCharsets.UTF_8))
          else
            out.write(buffer, 0, count)
            loop(total + count)
      loop(0)
    finally stream.close()

object HttpGet:
  val ConnectTimeoutMillis: Int = 5000
  val ReadTimeoutMillis: Int = 15000

  /** The most one request may take, headers and body together. */
  val TotalMillis: Int = 30000
  val MaxBodyBytes: Int = 8 * 1024 * 1024

  val Default: HttpGet = HttpGet(ConnectTimeoutMillis, ReadTimeoutMillis, TotalMillis, MaxBodyBytes)

  private val HostRejectedBody: String = "Host not allowed"

  /** How Vite's plain-text 403 for a host name outside server.allowedHosts starts. */
  private val NameRejectedBody: String = "Blocked request. This host"
  private val Forbidden: Int = 403

  /** One daemon thread that disconnects requests past their deadline. A request that ends cancels its timer. */
  private val Watchdog: ScheduledThreadPoolExecutor =
    val factory: ThreadFactory = task =>
      val thread = Thread(task, "chillmate-deadline")
      thread.setDaemon(true)
      thread
    val pool = ScheduledThreadPoolExecutor(1, factory)
    pool.setRemoveOnCancelPolicy(true)
    pool

  /** A non-200 reply. The API's loopback Host check and Vite's host name check both answer 403
    * with a plain-text body.
    */
  def failureOf(status: Int, body: String): LoadFailure =
    val text = Option(body).getOrElse("").trim
    if status == Forbidden && text == HostRejectedBody then LoadFailure.HostRejected
    else if status == Forbidden && text.startsWith(NameRejectedBody) then LoadFailure.NameRejected
    else if status >= 100 && status <= 599 then LoadFailure.Http(status, Wire.problemDetail(body))
    else LoadFailure.BadDocument
