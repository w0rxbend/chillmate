package chillmate.platform.scrape

import wvlet.uni.control.Control
import wvlet.uni.http.Http
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

enum MetricsReject:
  case TooLarge

enum ReadBody:
  case Text(body: String)
  case Invalid
  case Status(code: Int)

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
      if response.statusCode != 200 then ReadBody.Status(response.statusCode)
      else fromContent(response.header("Content-Type"), response.content)
    catch
      case http: HttpMaxRetryException if !RetriableHubError.transport(http) =>
        ReadBody.Status(http.statusCode)
      case http: HttpException if !RetriableHubError.transport(http) =>
        statusOrRethrow(http)

  def fromContent(contentType: Option[String], content: HttpContent): ReadBody =
    if !plainText(contentType) then ReadBody.Invalid else textOf(bytesOf(content))

  def readAtMost(input: InputStream): Either[MetricsReject, Array[Byte]] =
    val buffer = new Array[Byte](ChunkBytes)
    val accepted = new ByteArrayOutputStream()
    pull(input, buffer, accepted)

  private def textOf(bytes: Either[MetricsReject, Array[Byte]]): ReadBody =
    bytes match
      case Left(_) => ReadBody.Invalid
      case Right(raw) =>
        decode(raw) match
          case None       => ReadBody.Invalid
          case Some(text) => ReadBody.Text(text)

  private def bytesOf(content: HttpContent): Either[MetricsReject, Array[Byte]] =
    content match
      case stream: HttpContent.StreamContent =>
        Control.withResource(stream.openStream)(readAtMost)
      case other =>
        val bytes = other.toContentBytes
        if bytes.length > MaxBodyBytes then Left(MetricsReject.TooLarge) else Right(bytes)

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

  private def plainText(contentType: Option[String]): Boolean =
    contentType.exists(_.toLowerCase.startsWith("text/plain"))

  private def decode(bytes: Array[Byte]): Option[String] =
    val decoder = StandardCharsets.UTF_8
      .newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)
    try Some(decoder.decode(ByteBuffer.wrap(bytes)).toString)
    catch case _: CharacterCodingException => None

  private def statusOrRethrow(http: HttpException): ReadBody =
    http.statusCode match
      case Some(code) => ReadBody.Status(code)
      case None       => throw http
