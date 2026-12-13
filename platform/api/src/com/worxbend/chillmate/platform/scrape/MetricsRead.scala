package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.domain.ScrapeFailure
import com.worxbend.chillmate.platform.domain.ScrapeOutcome
import com.worxbend.chillmate.platform.text.StrictUtf8

import wvlet.uni.http.ContentType
import wvlet.uni.http.Http
import wvlet.uni.http.HttpChannelFactory
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import scala.annotation.tailrec
import scala.util.Using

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

  private[scrape] def guardNullIoMessages(factory: HttpChannelFactory): HttpChannelFactory =
    SafeIoChannel.wrapFactory(factory)

  def read(client: HttpSyncClient, metricsUrl: String): ReadBody =
    try
      val response = client.send(Request.get(metricsUrl))
      if response.statusCode != ScrapeOutcome.UpstreamOk then
        ScrapeHttpError.closeContent(response.content)
        if ScrapeFailure.isUpstreamErrorStatus(response.statusCode) then
          ReadBody.Status(response.statusCode)
        else
          throw new IOException(s"Invalid HTTP status code: ${response.statusCode}")
      else
        fromContent(responseContentType(response), response.content)
    catch
      case interrupted: InterruptedException =>
        Thread.currentThread().interrupt()
        throw interrupted
      case http @ (_: HttpMaxRetryException | _: HttpException) =>
        ScrapeHttpError.closeErrorResponses(http)
        recoverHttpFailure(http)

  def fromContent(contentType: Option[String], content: HttpContent): ReadBody =
    if !isPlainText(contentType) then
      ScrapeHttpError.closeContent(content)
      ReadBody.Invalid
    else textOf(bytesOf(content))

  def readAtMost(input: InputStream): Either[MetricsReject, Array[Byte]] =
    val buffer = new Array[Byte](ChunkBytes)
    val accepted = new ByteArrayOutputStream()
    pull(input, buffer, accepted)

  private def responseContentType(response: Response): Option[String] =
    response.headerValues("Content-Type") match
      case Seq()       => response.contentType.map(ContentType.value)
      case Seq(single) => Some(single)
      case _           => None

  private def recoverHttpFailure(http: Throwable): ReadBody =
    val cause = ScrapeHttpError.classify(http)
    cause match
      case ScrapeHttpError.Cause.Interrupted(interrupted) =>
        Thread.currentThread().interrupt()
        throw interrupted
      case _ if RetriableHubError.isRetriableCause(cause) =>
        throw http
      case ScrapeHttpError.Cause.Status(code, _) =>
        ReadBody.Status(code)
      case ScrapeHttpError.Cause.Other(Some(inner: HttpException)) =>
        throw inner
      case ScrapeHttpError.Cause.Transport(_) | ScrapeHttpError.Cause.Other(_) =>
        throw http

  private def textOf(bytes: Either[MetricsReject, Array[Byte]]): ReadBody =
    bytes match
      case Left(_) => ReadBody.Invalid
      case Right(raw) =>
        StrictUtf8.decode(raw) match
          case None       => ReadBody.Invalid
          case Some(text) => ReadBody.Text(text)

  private def bytesOf(content: HttpContent): Either[MetricsReject, Array[Byte]] =
    content match
      case stream: HttpContent.StreamContent => streamBytes(stream)
      case other                             => bufferedBytes(other)

  private def streamBytes(stream: HttpContent.StreamContent): Either[MetricsReject, Array[Byte]] =
    Option(stream.openStream) match
      case None =>
        if stream.length > MaxBodyBytes then Left(MetricsReject.TooLarge) else Right(Array.emptyByteArray)
      case Some(input) =>
        Using.resource(input) { open =>
          if stream.length > MaxBodyBytes then Left(MetricsReject.TooLarge) else readAtMost(open)
        }

  private def bufferedBytes(content: HttpContent): Either[MetricsReject, Array[Byte]] =
    if content.length > MaxBodyBytes then Left(MetricsReject.TooLarge)
    else
      val bytes = content.toContentBytes
      if bytes.length > MaxBodyBytes then Left(MetricsReject.TooLarge) else Right(bytes)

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
