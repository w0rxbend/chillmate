package com.worxbend.chillmate.platform.scrape

import wvlet.uni.http.Http
import wvlet.uni.http.HttpAsyncChannel
import wvlet.uni.http.HttpChannel
import wvlet.uni.http.HttpChannelFactory
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response

import com.worxbend.chillmate.platform.text.StrictUtf8

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.TimeoutException
import scala.annotation.tailrec
import scala.util.Using
import scala.util.control.NonFatal

object MetricsRead:
  val ConnectTimeoutMillis: Long = 5000L
  val ReadTimeoutMillis: Long = 10000L
  val MaxBodyBytes: Int = 1048576
  private val ChunkBytes: Int = 8192

  /** One process-wide client. noRetry so the gate's jitter policy is the only HTTP retry layer. */
  def sync(): HttpSyncClient =
    val config = Http.client
      .withConnectTimeoutMillis(ConnectTimeoutMillis)
      .withReadTimeoutMillis(ReadTimeoutMillis)
      .noFollowRedirects
      .noRetry
    config
      .withChannelFactory(guardNullIoMessages(config.channelFactory))
      .newSyncClient

  // wvlet.uni's HttpMaxRetryException.fromCause unwraps root cause and calls HttpContent.text(cause.getMessage),
  // which throws NPE when Java's HttpClient raises a ConnectException with a null message.
  // Intentionally omit `io` as cause so the unwrapper does not reach the null-message ConnectException.
  private def guardNullIoMessages(factory: HttpChannelFactory): HttpChannelFactory =
    new HttpChannelFactory:
      override def newChannel: HttpChannel =
        val delegate = factory.newChannel
        new HttpChannel:
          override def send(request: Request, config: HttpClientConfig): Response =
            try delegate.send(request, config)
            catch
              case io: IOException =>
                val message = Option(io.getMessage).filter(_.nonEmpty).getOrElse(io.getClass.getSimpleName)
                throw new IOException(message)
          override def close(): Unit = delegate.close()

      override def newAsyncChannel: HttpAsyncChannel = factory.newAsyncChannel

  def read(client: HttpSyncClient, metricsUrl: String): ReadBody =
    try
      val response = client.send(Request.get(metricsUrl))
      if response.statusCode != 200 then
        closeContent(response.content)
        ReadBody.Status(response.statusCode)
      else
        val contentType = response.headerValues("Content-Type") match
          case Seq(single) => Some(single)
          case _           => None
        fromContent(contentType, response.content)
    catch
      case http: HttpMaxRetryException =>
        Option(http.response).foreach(r => closeContent(r.content))
        if RetriableHubError.isRetriable(http) then throw http
        else maxRetryStatusOrRethrow(http)
      case http: HttpException =>
        http.response.foreach(r => closeContent(r.content))
        if RetriableHubError.isRetriable(http) then throw http
        else statusOrRethrow(http)

  def fromContent(contentType: Option[String], content: HttpContent): ReadBody =
    if !isPlainText(contentType) then
      closeContent(content)
      ReadBody.Invalid
    else textOf(bytesOf(content))

  def readAtMost(input: InputStream): Either[MetricsReject, Array[Byte]] =
    val buffer = new Array[Byte](ChunkBytes)
    val accepted = new ByteArrayOutputStream()
    pull(input, buffer, accepted)

  private def textOf(bytes: Either[MetricsReject, Array[Byte]]): ReadBody =
    bytes match
      case Left(_) => ReadBody.Invalid
      case Right(raw) =>
        StrictUtf8.decode(raw) match
          case None       => ReadBody.Invalid
          case Some(text) => ReadBody.Text(text)

  private def bytesOf(content: HttpContent): Either[MetricsReject, Array[Byte]] =
    content match
      case stream: HttpContent.StreamContent =>
        Using.resource(stream.openStream)(readAtMost)
      case other =>
        val bytes = other.toContentBytes
        if bytes.length > MaxBodyBytes then Left(MetricsReject.TooLarge) else Right(bytes)

  private def closeContent(content: HttpContent): Unit =
    content match
      case stream: HttpContent.StreamContent =>
        try
          val input = stream.openStream
          if input != null then input.close()
        catch
          case NonFatal(_) => () // Discard close errors on an already-rejected response stream.
      case _ => ()

  @tailrec
  private def pull(
      input: InputStream,
      buffer: Array[Byte],
      accepted: ByteArrayOutputStream,
  ): Either[MetricsReject, Array[Byte]] =
    val room = MaxBodyBytes - accepted.size()
    val read = input.read(buffer, 0, math.min(buffer.length, room + 1))
    if read < 0 then Right(accepted.toByteArray)
    else if read > room then Left(MetricsReject.TooLarge)
    else
      accepted.write(buffer, 0, read)
      pull(input, buffer, accepted)

  private def isPlainText(contentType: Option[String]): Boolean =
    contentType.exists { header =>
      val semicolon = header.indexOf(';')
      val mediaType = if semicolon >= 0 then header.substring(0, semicolon) else header
      mediaType.trim.toLowerCase(Locale.ROOT) == "text/plain"
    }

  @tailrec
  private def maxRetryStatusOrRethrow(http: HttpMaxRetryException): ReadBody =
    http.getCause match
      case _: IOException | _: TimeoutException =>
        throw http
      case interrupted: InterruptedException =>
        Thread.currentThread().interrupt()
        throw interrupted
      case inner: HttpException =>
        inner.response.foreach(r => closeContent(r.content))
        statusOrRethrow(inner)
      case inner: HttpMaxRetryException if inner ne http =>
        Option(inner.response).foreach(r => closeContent(r.content))
        maxRetryStatusOrRethrow(inner)
      case _ =>
        Option(http.response).map(_.statusCode).filter(_ > 0) match
          case Some(code) => ReadBody.Status(code)
          case None       => throw http

  private def statusOrRethrow(http: HttpException): ReadBody =
    http.statusCode.filter(_ > 0) match
      case Some(code) => ReadBody.Status(code)
      case None       => throw http
