package chillmate.platform.scrape

import wvlet.uni.control.ResultClass
import wvlet.uni.control.Retry
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpExceptionClassifier
import wvlet.uni.http.HttpMaxRetryException

import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeoutException

/** 410 is not retried. EOF, timeout, and other non-status failures follow HttpExceptionClassifier.
  * https://wvlet.org/uni/http/retry#exception-classification
  */
object RetriableHubError:
  def transportStatus(code: Int): Boolean =
    code == 408 || code == 429 || code >= 500

  def transport(error: Throwable): Boolean =
    error match
      case eof: EOFException   => classified(eof)
      case _: IOException      => true
      case timeout: TimeoutException => classified(timeout)
      case http: HttpException => statusRetry(http)
      case http: HttpMaxRetryException =>
        transportStatus(http.statusCode) || Option(http.getCause).exists(transport)
      case other => classified(other)

  private def statusRetry(http: HttpException): Boolean =
    http.statusCode match
      case Some(410)  => false
      case Some(code) => transportStatus(code) || http.isRetryable
      case None       => http.isRetryable || classified(http)

  private def classified(error: Throwable): Boolean =
    HttpExceptionClassifier.classifyExecutionFailure(error).isRetryable

  def classify: PartialFunction[Throwable, ResultClass.Failed] =
    case error if transport(error) => ResultClass.retryableFailure(error)
    case error                     => ResultClass.nonRetryableFailure(error)

  def policy(maxRetry: Int, initialMillis: Int, maxMillis: Int): Retry.RetryContext =
    Retry
      .withJitter(
        maxRetry = maxRetry,
        initialIntervalMillis = initialMillis,
        maxIntervalMillis = maxMillis,
        multiplier = 1.5,
      )
      .retryOn(classify)
