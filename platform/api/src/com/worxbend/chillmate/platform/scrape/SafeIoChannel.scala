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
  * which throws NPE when Java's HttpClient raises a ConnectException with a null message. Rewriting omits `io`
  * as cause so the unwrapper does not reach it while preserving EOFException subtype and stack trace.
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
          throw sanitizeIoException(io)

    override def close(): Unit = delegate.close()

  private def hasEmptyMessageInChain(root: Throwable): Boolean =
    ScrapeHttpError.causeChainExists(root)(cause => Option(cause.getMessage).forall(_.isEmpty))

  private def sanitizeIoException(io: IOException): IOException =
    val fallbackName = Option(io.getClass.getSimpleName).filter(_.nonEmpty).getOrElse("IOException")
    val message = Option(io.getMessage).filter(_.nonEmpty).getOrElse(fallbackName)
    val replacement: IOException =
      io match
        case _: EOFException => new EOFException(message)
        case _               => new IOException(message)
    replacement.setStackTrace(io.getStackTrace)
    replacement
