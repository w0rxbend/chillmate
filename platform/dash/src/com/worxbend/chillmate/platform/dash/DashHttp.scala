package com.worxbend.chillmate.platform.dash

import wvlet.uni.control.Retry
import wvlet.uni.http.Http
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response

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
      .withChannelFactory(DashSafeIoChannel.wrapFactory(config.channelFactory))
      .newSyncClient

  def body(client: HttpSyncClient, url: String): Either[DashFailure, HttpReply] =
    try payload(client.send(Request.get(url)))
    catch
      case error @ (_: HttpMaxRetryException | _: HttpException) => httpOrRetryFailure(error)
      case retry: Retry.MaxRetryException                        => unreachableFailure(retry)
      case io: IOException                                       => unreachableFailure(io)
      case timeout: TimeoutException                             => unreachableFailure(timeout)
      case interrupted: InterruptedException                     => unreachableFailure(interrupted)

  private[dash] def causeChain(start: Throwable): Vector[Throwable] =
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

  private def discardAsUnreachable(chain: Vector[Throwable], interrupted: Boolean): Either[DashFailure, HttpReply] =
    closeDiscardedResponses(chain)
    if interrupted then Thread.currentThread().interrupt()
    Left(DashFailure.Unreachable)

  private def unreachableFailure(error: Throwable): Either[DashFailure, HttpReply] =
    val chain = causeChain(error)
    discardAsUnreachable(chain, chain.exists(isInterrupted))

  // HttpMaxRetryException.fromCause synthesizes an HTTP 500 response for non-HTTP causes,
  // so interrupts and transport failures anywhere in the cause chain take precedence over attached responses.
  private def interruptOrTransportFailure(chain: Vector[Throwable]): Option[Either[DashFailure, HttpReply]] =
    val interrupted = chain.exists(isInterrupted)
    if interrupted || chain.exists(isTransportCause) then Some(discardAsUnreachable(chain, interrupted))
    else None

  private def httpOrRetryFailure(error: Throwable): Either[DashFailure, HttpReply] =
    val chain = causeChain(error)
    interruptOrTransportFailure(chain).getOrElse(unwrapFailure(chain))

  private def unwrapFailure(chain: Vector[Throwable]): Either[DashFailure, HttpReply] =
    @tailrec
    def loop(index: Int, retryResponse: Option[Response]): Either[DashFailure, HttpReply] =
      if index >= chain.length then errorResponseFailure(retryResponse, fallbackStatus = None, chain)
      else
        chain(index) match
          case http: HttpException =>
            if http.response.isDefined || http.statusCode.isDefined then
              errorResponseFailure(http.response, http.statusCode, chain)
            else loop(index + 1, retryResponse = None)
          case retry: HttpMaxRetryException =>
            loop(index + 1, Option(retry.response))
          case _ =>
            loop(index + 1, retryResponse)

    loop(0, None)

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
