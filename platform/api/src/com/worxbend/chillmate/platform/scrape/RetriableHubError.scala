package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.domain.ScrapeFailure

import wvlet.uni.control.ResultClass
import wvlet.uni.control.Retry
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpExceptionClassifier

import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeoutException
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
      case ScrapeHttpError.Cause.Interrupted(_)                        => false
      case ScrapeHttpError.Cause.Transport(eof: EOFException)          => classified(eof)
      case ScrapeHttpError.Cause.Transport(_: IOException)             => true
      case ScrapeHttpError.Cause.Transport(timeout: TimeoutException)  => classified(timeout)
      case ScrapeHttpError.Cause.Transport(other)                      => classified(other)
      case ScrapeHttpError.Cause.Status(410, _)                        => false
      case ScrapeHttpError.Cause.Status(code, http: HttpException)     => isRetriableStatus(code) || http.isRetryable
      case ScrapeHttpError.Cause.Status(code, _)                       => isRetriableStatus(code)
      case ScrapeHttpError.Cause.Other(Some(http: HttpException))      => http.isRetryable || classified(http)
      case ScrapeHttpError.Cause.Other(Some(other))                    => classified(other)
      case ScrapeHttpError.Cause.Other(None)                           => false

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
