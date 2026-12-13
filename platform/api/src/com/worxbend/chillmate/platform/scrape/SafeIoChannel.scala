package com.worxbend.chillmate.platform.scrape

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
  * which throws NPE when Java's HttpClient raises a ConnectException with a null message. Any InterruptedException
  * in the cause chain is preserved with the interrupt flag restored before rewriting omits `io` as cause.
  */
private[scrape] object SafeIoChannel:
  def wrapFactory(factory: HttpChannelFactory): HttpChannelFactory =
    new SafeIoChannelFactory(factory)

  private final class SafeIoChannelFactory(delegate: HttpChannelFactory) extends HttpChannelFactory:
    override def newChannel: HttpChannel = new SafeIoChannel(delegate.newChannel)
    override def newAsyncChannel: HttpAsyncChannel = delegate.newAsyncChannel

  private final class SafeIoChannel(delegate: HttpChannel) extends HttpChannel:
    override def send(request: Request, config: HttpClientConfig): Response =
      try delegate.send(request, config)
      catch
        case io: IOException if hasEmptyMessageInChain(io) =>
          ScrapeHttpError.findInterrupted(io) match
            case Some(interrupted) =>
              Thread.currentThread().interrupt()
              throw sanitizeInterrupted(interrupted)
            case None =>
              throw sanitizeIoException(io)

    override def close(): Unit = delegate.close()

  private def hasEmptyMessageInChain(root: Throwable): Boolean =
    ScrapeHttpError.causeChainExists(root)(cause => Option(cause.getMessage).forall(_.isEmpty))

  private def sanitizeInterrupted(interrupted: InterruptedException): InterruptedException =
    if Option(interrupted.getMessage).exists(_.nonEmpty) && !hasEmptyMessageInChain(interrupted) then interrupted
    else
      val replacement = new InterruptedException(nonEmptyMessage(interrupted, "InterruptedException"))
      replacement.setStackTrace(interrupted.getStackTrace)
      replacement

  private def sanitizeIoException(io: IOException): IOException =
    val message = nonEmptyMessage(io, "IOException")
    val replacement: IOException =
      io match
        case _: EOFException => new EOFException(message)
        case _               => new IOException(message)
    replacement.setStackTrace(io.getStackTrace)
    replacement

  private def nonEmptyMessage(error: Throwable, defaultName: String): String =
    val fallbackName = Option(error.getClass.getSimpleName).filter(_.nonEmpty).getOrElse(defaultName)
    Option(error.getMessage).filter(_.nonEmpty).getOrElse(fallbackName)
