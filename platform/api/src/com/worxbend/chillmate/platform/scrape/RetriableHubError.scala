package com.worxbend.chillmate.platform.scrape

import wvlet.uni.control.ResultClass
import wvlet.uni.control.Retry
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpExceptionClassifier
import wvlet.uni.http.HttpMaxRetryException

import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeoutException
import scala.annotation.tailrec
import scala.util.control.NonFatal

/** 410 is not retried. EOF, timeout, and other non-status failures follow HttpExceptionClassifier.
  * https://wvlet.org/uni/http/retry#exception-classification
  */
object RetriableHubError:
  def isRetriableStatus(code: Int): Boolean =
    code == 408 || code == 429 || code >= 500

  def isRetriable(error: Throwable): Boolean =
    error match
      case _: InterruptedException     => false
      case eof: EOFException           => classified(eof)
      case _: IOException              => true
      case timeout: TimeoutException   => classified(timeout)
      case http: HttpException         => statusRetry(http)
      case http: HttpMaxRetryException => maxRetryRetriable(http)
      case other                       => classified(other)

  @tailrec
  private def maxRetryRetriable(http: HttpMaxRetryException): Boolean =
    http.getCause match
      case _: InterruptedException                       => false
      case inner: HttpMaxRetryException if inner ne http => maxRetryRetriable(inner)
      case cause =>
        Option(http.response).exists(r => isRetriableStatus(r.statusCode)) ||
          Option(cause).exists(isRetriable)

  private def statusRetry(http: HttpException): Boolean =
    http.statusCode match
      case Some(410)  => false
      case Some(code) => isRetriableStatus(code) || http.isRetryable
      case None       => http.isRetryable || classified(http)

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
