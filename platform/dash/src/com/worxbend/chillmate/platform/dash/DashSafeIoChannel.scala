package com.worxbend.chillmate.platform.dash

import wvlet.uni.http.HttpAsyncChannel
import wvlet.uni.http.HttpChannel
import wvlet.uni.http.HttpChannelFactory
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.Request
import wvlet.uni.http.Response

import java.io.EOFException
import java.io.IOException

/** Wraps an HttpChannelFactory so IOExceptions with null or empty messages in their cause chain are rewritten.
  *
  * wvlet.uni's HttpMaxRetryException.fromCause unwraps root cause and calls HttpContent.text(cause.getMessage),
  * which throws NPE when Java's HttpClient raises a ConnectException with a null message. Only rewrite when the
  * exception or its cause chain contains a null/empty message; if an InterruptedException appears in the chain,
  * restore the interrupt flag and throw a non-blank InterruptedException so interrupt status is never dropped.
  */
private[dash] object DashSafeIoChannel:
  def wrapFactory(delegate: HttpChannelFactory): HttpChannelFactory =
    new SafeIoChannelFactory(delegate)

  private final class SafeIoChannelFactory(delegate: HttpChannelFactory) extends HttpChannelFactory:
    override def newChannel: HttpChannel = new SafeIoChannel(delegate.newChannel)
    override def newAsyncChannel: HttpAsyncChannel = delegate.newAsyncChannel

  private[dash] final class SafeIoChannel(delegate: HttpChannel) extends HttpChannel:
    override def send(request: Request, config: HttpClientConfig): Response =
      try delegate.send(request, config)
      catch
        case io: IOException =>
          val chain = DashHttp.causeChain(io)
          if !hasBlankMessageInChain(chain) then throw io
          else
            chain.collectFirst { case interrupted: InterruptedException => interrupted } match
              case Some(interrupted) =>
                Thread.currentThread().interrupt()
                throw rewriteInterrupted(interrupted)
              case None =>
                throw rewriteIoException(io)

    override def close(): Unit = delegate.close()

  private def hasBlankMessageInChain(chain: Vector[Throwable]): Boolean =
    chain.exists(cause => Option(cause.getMessage).forall(_.isEmpty))

  private def rewriteInterrupted(interrupted: InterruptedException): InterruptedException =
    if Option(interrupted.getMessage).exists(_.nonEmpty) && !hasBlankMessageInChain(DashHttp.causeChain(interrupted)) then
      interrupted
    else
      val rewritten = new InterruptedException(nonBlankMessage(interrupted))
      rewritten.setStackTrace(interrupted.getStackTrace)
      rewritten

  private def rewriteIoException(io: IOException): IOException =
    val message = nonBlankMessage(io)
    val rewritten =
      io match
        case _: EOFException => new EOFException(message)
        case _               => new IOException(message)
    rewritten.setStackTrace(io.getStackTrace)
    rewritten

  private def nonBlankMessage(error: Throwable): String =
    val fallback = Option(error.getClass.getSimpleName).filter(_.nonEmpty).getOrElse(error.getClass.getName)
    Option(error.getMessage).filter(_.nonEmpty).getOrElse(fallback)
