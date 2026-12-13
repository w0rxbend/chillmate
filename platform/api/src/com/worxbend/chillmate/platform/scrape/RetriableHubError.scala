package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.domain.ScrapeFailure

import wvlet.uni.control.ResultClass
import wvlet.uni.control.Retry
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpExceptionClassifier

import java.io.EOFException
import java.io.IOException
import scala.util.control.NonFatal

/** 410 is not retried. EOF, timeout, and other non-status failures follow HttpExceptionClassifier.
  * https://wvlet.org/uni/http/retry#exception-classification
  */
object RetriableHubError:
  def isRetriableStatus(code: Int): Boolean =
    ScrapeFailure.isUpstreamErrorStatus(code) && (code == 408 || code == 429 || code >= 500)

  def isRetriable(error: Throwable): Boolean =
    isRetriableCause(ScrapeHttpError.classify(error))

  private[scrape] def isRetriableCause(cause: ScrapeHttpError.Cause): Boolean =
    cause match
      case ScrapeHttpError.Cause.Interrupted(_)    => false
      case ScrapeHttpError.Cause.Transport(error)  => isRetriableTransport(error)
      case ScrapeHttpError.Cause.Status(code, src) => isRetriableStatusCause(code, src)
      case ScrapeHttpError.Cause.Other(maybeError) => isRetriableOther(maybeError)

  private def isRetriableTransport(error: Throwable): Boolean =
    error match
      case eof: EOFException => classified(eof)
      case _: IOException    => true
      case other             => classified(other)

  private def isRetriableStatusCause(code: Int, source: Throwable): Boolean =
    if code == 410 then false
    else
      source match
        case http: HttpException => isRetriableStatus(code) || http.isRetryable
        case _                   => isRetriableStatus(code)

  private def isRetriableOther(error: Option[Throwable]): Boolean =
    error match
      case Some(http: HttpException) => http.isRetryable || classified(http)
      case Some(other)               => classified(other)
      case None                      => false

  private def classified(error: Throwable): Boolean =
    HttpExceptionClassifier.classifyExecutionFailure(error).isRetryable

  def classify: PartialFunction[Throwable, ResultClass.Failed] =
    case NonFatal(error) if isRetriable(error) => ResultClass.retryableFailure(error)
    case NonFatal(error)                       => ResultClass.nonRetryableFailure(error)

  def policy(maxRetry: Int, initialMillis: Int, maxMillis: Int): Retry.RetryContext =
    Retry
      .withJitter(
        maxRetry = maxRetry,
        initialIntervalMillis = initialMillis,
        maxIntervalMillis = maxMillis,
        multiplier = 1.5,
      )
      .retryOn(classify)
