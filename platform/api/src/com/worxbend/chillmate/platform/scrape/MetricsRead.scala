package com.worxbend.chillmate.platform.scrape

import wvlet.uni.http.Http
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request

import com.worxbend.chillmate.platform.text.StrictUtf8

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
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
    Http.client
      .withConnectTimeoutMillis(ConnectTimeoutMillis)
      .withReadTimeoutMillis(ReadTimeoutMillis)
      .noFollowRedirects
      .noRetry
      .newSyncClient

  def read(client: HttpSyncClient, metricsUrl: String): ReadBody =
    try
      val response = client.send(Request.get(metricsUrl))
      if response.statusCode != 200 then
        closeContent(response.content)
        ReadBody.Status(response.statusCode)
      else fromContent(response.header("Content-Type"), response.content)
    catch
      case http: HttpMaxRetryException if !RetriableHubError.isRetriable(http) =>
        ReadBody.Status(http.statusCode)
      case http: HttpException if !RetriableHubError.isRetriable(http) =>
        statusOrRethrow(http)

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

  private def statusOrRethrow(http: HttpException): ReadBody =
    http.statusCode match
      case Some(code) => ReadBody.Status(code)
      case None       => throw http
