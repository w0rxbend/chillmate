package com.worxbend.chillmate.platform.dash

import wvlet.uni.control.Retry
import wvlet.uni.http.Http
import wvlet.uni.http.HttpAsyncChannel
import wvlet.uni.http.HttpChannel
import wvlet.uni.http.HttpChannelFactory
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response

import java.io.EOFException
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.TimeoutException
import scala.annotation.tailrec

private[dash] object DashHttp:
  private val ConnectTimeoutMillis: Long = 5000L
  private val ReadTimeoutMillis: Long = 10000L
  private val MinHttpStatus: Int = 100
  private val MaxHttpStatus: Int = 599
  private val HttpOkStatus: Int = 200

  final case class HttpReply(statusCode: Int, body: String)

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
      case retry: Retry.MaxRetryException  => unreachableFailure(retry)
      case io: IOException                 => unreachableFailure(io)
      case timeout: TimeoutException       => unreachableFailure(timeout)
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
    causeChain(error).exists(cause => Option(cause.getMessage).forall(_.isEmpty))

  private def rewriteIoException(io: IOException): IOException =
    val fallback = Option(io.getClass.getSimpleName).filter(_.nonEmpty).getOrElse(io.getClass.getName)
    val message = Option(io.getMessage).filter(_.nonEmpty).getOrElse(fallback)
    val rewritten =
      io match
        case _: EOFException => new EOFException(message)
        case _               => new IOException(message)
    rewritten.setStackTrace(io.getStackTrace)
    rewritten

  private def causeChain(start: Throwable): Vector[Throwable] =
    val seen = Collections.newSetFromMap(new IdentityHashMap[Throwable, java.lang.Boolean]())
    val chain = Vector.newBuilder[Throwable]

    @tailrec
    def loop(current: Throwable): Vector[Throwable] =
      if current == null || !seen.add(current) then chain.result()
      else
        chain += current
        loop(current.getCause)

    loop(start)

  private def isInterrupted(error: Throwable): Boolean =
    error match
      case _: InterruptedException => true
      case _                       => false

  private def isTransportCause(error: Throwable): Boolean =
    error match
      case _: IOException | _: TimeoutException | _: Retry.MaxRetryException => true
      case _                                                                 => false

  private def isValidStatus(statusCode: Int): Boolean =
    statusCode >= MinHttpStatus && statusCode <= MaxHttpStatus

  private def isErrorStatus(statusCode: Int): Boolean =
    isValidStatus(statusCode) && statusCode != HttpOkStatus

  private def attachedResponse(error: Throwable): Option[Response] =
    error match
      case maxRetry: HttpMaxRetryException => Option(maxRetry.response)
      case http: HttpException             => http.response
      case _                               => None

  private def closeDiscardedResponses(chain: Vector[Throwable], keep: Option[Response] = None): Unit =
    val closed = Collections.newSetFromMap(new IdentityHashMap[Response, java.lang.Boolean]())
    keep.foreach { response => val _ = closed.add(response) }
    chain.foreach { error =>
      attachedResponse(error).foreach { response =>
        if closed.add(response) then DashBodyReader.closeContent(response.content)
      }
    }

  private def unreachableFailure(error: Throwable): Either[DashFailure, HttpReply] =
    val chain = causeChain(error)
    closeDiscardedResponses(chain)
    if chain.exists(isInterrupted) then Thread.currentThread().interrupt()
    Left(DashFailure.Unreachable)

  // HttpMaxRetryException.fromCause synthesizes an HTTP 500 response for non-HTTP causes,
  // so interrupts and transport failures anywhere in the cause chain take precedence over attached responses.
  private def interruptOrTransportFailure(chain: Vector[Throwable]): Option[Either[DashFailure, HttpReply]] =
    if chain.exists(isInterrupted) then
      closeDiscardedResponses(chain)
      Thread.currentThread().interrupt()
      Some(Left(DashFailure.Unreachable))
    else if chain.exists(isTransportCause) then
      closeDiscardedResponses(chain)
      Some(Left(DashFailure.Unreachable))
    else None

  private def maxRetryFailure(error: HttpMaxRetryException): Either[DashFailure, HttpReply] =
    val chain = causeChain(error)
    interruptOrTransportFailure(chain).getOrElse(unwrapMaxRetry(error, chain))

  private def unwrapMaxRetry(
      root: HttpMaxRetryException,
      chain: Vector[Throwable]
  ): Either[DashFailure, HttpReply] =
    val seen = Collections.newSetFromMap(new IdentityHashMap[Throwable, java.lang.Boolean]())

    @tailrec
    def loop(current: HttpMaxRetryException): Either[DashFailure, HttpReply] =
      val _ = seen.add(current)
      current.getCause match
        case http: HttpException =>
          errorResponseFailure(http.response, http.statusCode, chain)
        case inner: HttpMaxRetryException if !seen.contains(inner) =>
          loop(inner)
        case _ =>
          errorResponseFailure(Option(current.response), fallbackStatus = None, chain)

    loop(root)

  private def httpFailure(http: HttpException): Either[DashFailure, HttpReply] =
    val chain = causeChain(http)
    interruptOrTransportFailure(chain).getOrElse(errorResponseFailure(http.response, http.statusCode, chain))

  private def errorResponseFailure(
      response: Option[Response],
      fallbackStatus: Option[Int],
      chain: Vector[Throwable]
  ): Either[DashFailure, HttpReply] =
    response match
      case Some(resp) if isErrorStatus(resp.statusCode) =>
        closeDiscardedResponses(chain, keep = Some(resp))
        payload(resp)
      case Some(_) =>
        closeDiscardedResponses(chain)
        Left(DashFailure.Unreachable)
      case None =>
        closeDiscardedResponses(chain)
        fallbackStatus.filter(isErrorStatus) match
          case Some(code) => Left(DashFailure.Status(code))
          case None       => Left(DashFailure.Unreachable)

  private def payload(response: Response): Either[DashFailure, HttpReply] =
    if !isValidStatus(response.statusCode) then
      DashBodyReader.closeContent(response.content)
      Left(DashFailure.Unreachable)
    else
      try readPayload(response)
      catch case _: IOException => Left(DashFailure.Unreachable)

  private def readPayload(response: Response): Either[DashFailure, HttpReply] =
    DashBodyReader.read(response.content) match
      case DashBodyReader.BodyRead.Text(text) =>
        Right(HttpReply(response.statusCode, text))
      case DashBodyReader.BodyRead.Empty | DashBodyReader.BodyRead.Oversized | DashBodyReader.BodyRead.MalformedUtf8
          if response.statusCode != HttpOkStatus =>
        Right(HttpReply(response.statusCode, ""))
      case DashBodyReader.BodyRead.Empty | DashBodyReader.BodyRead.Oversized | DashBodyReader.BodyRead.MalformedUtf8 =>
        Left(DashFailure.Rejected)
