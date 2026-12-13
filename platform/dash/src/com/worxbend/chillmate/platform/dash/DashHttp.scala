package com.worxbend.chillmate.platform.dash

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

import java.io.EOFException
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.TimeoutException
import scala.annotation.tailrec
import scala.util.Using
import scala.util.control.NonFatal

private[dash] object DashHttp:
  private val ConnectTimeoutMillis: Long = 5000L
  private val ReadTimeoutMillis: Long = 10000L
  private val MaxBodyChars: Int = 1048576
  private val MaxBodyBytes: Long = MaxBodyChars.toLong * 3L
  private val StreamBufferChars: Int = 8192

  final case class HttpReply(statusCode: Int, body: String)

  private enum BodyRead:
    case Empty
    case Text(value: String)
    case Oversized

  def open(): HttpSyncClient =
    val config = Http.client
      .withConnectTimeoutMillis(ConnectTimeoutMillis)
      .withReadTimeoutMillis(ReadTimeoutMillis)
      .noFollowRedirects
      .noRetry
    config
      .withChannelFactory(new SafeIoChannelFactory(config.channelFactory))
      .newSyncClient

  def body(client: HttpSyncClient, url: String): Either[DashFailure, HttpReply] =
    try payload(client.send(Request.get(url)))
    catch
      case maxRetry: HttpMaxRetryException => maxRetryFailure(maxRetry)
      case http: HttpException             => httpFailure(http)
      case _: IOException                  => Left(DashFailure.Unreachable)
      case _: TimeoutException             => Left(DashFailure.Unreachable)
      case _: InterruptedException =>
        Thread.currentThread().interrupt()
        Left(DashFailure.Unreachable)

  // wvlet.uni's HttpMaxRetryException.fromCause unwraps root cause and calls HttpContent.text(cause.getMessage),
  // which throws NPE when Java's HttpClient raises a ConnectException with a null message.
  // Only rewrite when the exception or its cause chain contains a null/empty message; omit the cause so the
  // unwrapper cannot reach the blank-message exception while preserving stack trace and EOFException subtype.
  private final class SafeIoChannelFactory(delegate: HttpChannelFactory) extends HttpChannelFactory:
    override def newChannel: HttpChannel = new SafeIoChannel(delegate.newChannel)
    override def newAsyncChannel: HttpAsyncChannel = delegate.newAsyncChannel

  private[dash] final class SafeIoChannel(delegate: HttpChannel) extends HttpChannel:
    override def send(request: Request, config: HttpClientConfig): Response =
      try delegate.send(request, config)
      catch
        case io: IOException if hasBlankMessageInChain(io) =>
          throw rewriteIoException(io)

    override def close(): Unit = delegate.close()

  private def hasBlankMessageInChain(error: Throwable): Boolean =
    causeChainExists(error)(cause => Option(cause.getMessage).forall(_.isEmpty))

  private def rewriteIoException(io: IOException): IOException =
    val fallback = Option(io.getClass.getSimpleName).filter(_.nonEmpty).getOrElse(io.getClass.getName)
    val message = Option(io.getMessage).filter(_.nonEmpty).getOrElse(fallback)
    val rewritten =
      io match
        case _: EOFException => new EOFException(message)
        case _               => new IOException(message)
    rewritten.setStackTrace(io.getStackTrace)
    rewritten

  private def causeChainExists(start: Throwable)(predicate: Throwable => Boolean): Boolean =
    val seen = Collections.newSetFromMap(new IdentityHashMap[Throwable, java.lang.Boolean]())

    @tailrec
    def loop(current: Throwable): Boolean =
      if current == null || !seen.add(current) then false
      else if predicate(current) then true
      else loop(current.getCause)

    loop(start)

  private def restoreInterruptIfInterrupted(cause: Throwable): Unit =
    val wasInterrupted = causeChainExists(cause) {
      case _: InterruptedException => true
      case _                       => false
    }
    if wasInterrupted then Thread.currentThread().interrupt()

  private def isErrorStatus(statusCode: Int): Boolean = statusCode > 0 && statusCode != 200

  private def closeContent(content: HttpContent): Unit =
    content match
      case stream: HttpContent.StreamContent =>
        try Option(stream.openStream).foreach(_.close())
        catch case NonFatal(_) => () // Discard close errors on an already-rejected response stream.
      case _ => ()

  private def closeResponse(response: Response): Unit =
    Option(response).foreach(r => closeContent(r.content))

  // HttpMaxRetryException.fromCause synthesizes an HTTP 500 response for IOException causes,
  // so transport errors must be unwrapped before consulting error.response.
  @tailrec
  private def maxRetryFailure(error: HttpMaxRetryException): Either[DashFailure, HttpReply] =
    error.getCause match
      case _: IOException | _: TimeoutException =>
        closeResponse(error.response)
        Left(DashFailure.Unreachable)
      case _: InterruptedException =>
        closeResponse(error.response)
        Thread.currentThread().interrupt()
        Left(DashFailure.Unreachable)
      case http: HttpException =>
        if !http.response.exists(_ eq error.response) then closeResponse(error.response)
        httpFailure(http)
      case inner: HttpMaxRetryException if inner ne error =>
        if error.response ne inner.response then closeResponse(error.response)
        maxRetryFailure(inner)
      case _ =>
        maxRetryFallback(error)

  private def maxRetryFallback(error: HttpMaxRetryException): Either[DashFailure, HttpReply] =
    Option(error.response) match
      case Some(response) if isErrorStatus(response.statusCode) =>
        payload(response)
      case Some(response) =>
        closeContent(response.content)
        restoreInterruptIfInterrupted(error.getCause)
        Left(DashFailure.Unreachable)
      case None =>
        restoreInterruptIfInterrupted(error.getCause)
        Left(DashFailure.Unreachable)

  private def httpFailure(http: HttpException): Either[DashFailure, HttpReply] =
    http.response match
      case Some(response) if isErrorStatus(response.statusCode) =>
        payload(response)
      case Some(response) =>
        closeContent(response.content)
        restoreInterruptIfInterrupted(http.getCause)
        Left(DashFailure.Unreachable)
      case None =>
        http.statusCode.filter(isErrorStatus) match
          case Some(code) => Left(DashFailure.Status(code))
          case None =>
            restoreInterruptIfInterrupted(http.getCause)
            Left(DashFailure.Unreachable)

  private def payload(response: Response): Either[DashFailure, HttpReply] =
    if response.statusCode <= 0 then
      closeContent(response.content)
      Left(DashFailure.Unreachable)
    else
      try readPayload(response)
      catch case _: IOException => Left(DashFailure.Unreachable)

  private def readPayload(response: Response): Either[DashFailure, HttpReply] =
    readContent(response.content) match
      case BodyRead.Text(text) =>
        Right(HttpReply(response.statusCode, text))
      case BodyRead.Empty | BodyRead.Oversized if response.statusCode != 200 =>
        Right(HttpReply(response.statusCode, ""))
      case BodyRead.Empty | BodyRead.Oversized =>
        Left(DashFailure.Rejected)

  private def readContent(content: HttpContent): BodyRead =
    content match
      case HttpContent.Empty                 => BodyRead.Empty
      case stream: HttpContent.StreamContent => readStream(stream)
      case text: HttpContent.TextContent     => boundText(text.text)
      case bytes: HttpContent.ByteContent    => readBytes(bytes)
      case other                             => readFallback(other)

  private def readStream(stream: HttpContent.StreamContent): BodyRead =
    Option(stream.openStream) match
      case None => BodyRead.Empty
      case Some(input) =>
        if stream.length > MaxBodyBytes then Using.resource(input)(_ => BodyRead.Oversized)
        else Using.resource(new InputStreamReader(input, StandardCharsets.UTF_8))(readBounded)

  private def readBounded(reader: InputStreamReader): BodyRead =
    val buffer = new Array[Char](StreamBufferChars)
    val out = new StringBuilder

    @tailrec
    def loop(): BodyRead =
      val read = reader.read(buffer)
      if read == -1 then if out.isEmpty then BodyRead.Empty else BodyRead.Text(out.toString)
      else if out.length + read > MaxBodyChars then BodyRead.Oversized
      else
        out.appendAll(buffer, 0, read)
        loop()

    loop()

  private def readBytes(bytes: HttpContent.ByteContent): BodyRead =
    if bytes.bytes.isEmpty then BodyRead.Empty
    else if bytes.bytes.length.toLong > MaxBodyBytes then BodyRead.Oversized
    else bytes.asString.fold(BodyRead.Empty)(boundText)

  private def readFallback(content: HttpContent): BodyRead =
    if content.length > MaxBodyBytes then BodyRead.Oversized
    else content.asString.fold(BodyRead.Empty)(boundText)

  private def boundText(text: String): BodyRead =
    if text.isEmpty then BodyRead.Empty
    else if text.length > MaxBodyChars then BodyRead.Oversized
    else BodyRead.Text(text)
