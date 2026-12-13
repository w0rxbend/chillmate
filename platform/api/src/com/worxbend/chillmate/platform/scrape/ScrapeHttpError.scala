package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.domain.ScrapeFailure

import wvlet.uni.control.Retry
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException

import java.io.IOException
import java.util.IdentityHashMap
import java.util.concurrent.TimeoutException
import scala.annotation.tailrec
import scala.util.control.NonFatal

/** Unwraps nested HTTP/retry failures so transport errors, interruptions, and wrapped statuses are classified
  * before trusting HttpMaxRetryException's synthetic HTTP 500 response.
  */
private[scrape] object ScrapeHttpError:
  enum Cause:
    case Interrupted(error: InterruptedException)
    case Transport(cause: Throwable)
    case Status(code: Int, source: Throwable)
    case Other(cause: Option[Throwable])

  private enum Step:
    case Done(cause: Cause)
    case Unwrap(next: Throwable)

  def classify(error: Throwable): Cause =
    findInterrupted(error) match
      case Some(interrupted) => Cause.Interrupted(interrupted)
      case None              => unwrap(error)

  private[scrape] def findInterrupted(root: Throwable): Option[InterruptedException] =
    findInCauseChain(root) {
      case _: InterruptedException => true
      case _                       => false
    }.collect { case interrupted: InterruptedException => interrupted }

  def causeChainExists(root: Throwable)(predicate: Throwable => Boolean): Boolean =
    findInCauseChain(root)(predicate).isDefined

  def findInCauseChain(root: Throwable)(predicate: Throwable => Boolean): Option[Throwable] =
    val seen = new IdentityHashMap[Throwable, java.lang.Boolean]()

    @tailrec
    def walk(current: Throwable): Option[Throwable] =
      if current == null || seen.put(current, java.lang.Boolean.TRUE) != null then None
      else if predicate(current) then Some(current)
      else walk(current.getCause)

    walk(root)

  def closeErrorResponses(error: Throwable): Unit =
    val seen = new IdentityHashMap[Throwable, java.lang.Boolean]()

    @tailrec
    def walk(current: Throwable): Unit =
      if current != null && seen.put(current, java.lang.Boolean.TRUE) == null then
        closeResponseOf(current)
        walk(current.getCause)

    walk(error)

  def closeContent(content: HttpContent): Unit =
    content match
      case stream: HttpContent.StreamContent =>
        try Option(stream.openStream).foreach(_.close())
        catch
          case NonFatal(_) => () // Discard close errors on an already-rejected response stream.
      case _ => ()

  private def unwrap(error: Throwable): Cause =
    val seen = new IdentityHashMap[Throwable, java.lang.Boolean]()

    @tailrec
    def loop(current: Throwable): Cause =
      if current == null || seen.put(current, java.lang.Boolean.TRUE) != null then
        Cause.Other(None)
      else
        step(current, seen) match
          case Step.Done(cause)  => cause
          case Step.Unwrap(next) => loop(next)

    loop(error)

  private def step(current: Throwable, seen: IdentityHashMap[Throwable, java.lang.Boolean]): Step =
    current match
      case transport @ (_: IOException | _: TimeoutException) => Step.Done(Cause.Transport(transport))
      case expired: Retry.MaxRetryException                   => stepRetryExpired(expired, seen)
      case http: HttpMaxRetryException                        => stepMaxRetry(http, seen)
      case http: HttpException                                => stepHttpException(http, seen)
      case other                                              => Step.Done(Cause.Other(Some(other)))

  private def stepRetryExpired(
      expired: Retry.MaxRetryException,
      seen: IdentityHashMap[Throwable, java.lang.Boolean],
  ): Step =
    findNextUnwrappable(expired.getCause, seen) match
      case Some(nested) => Step.Unwrap(nested)
      case None         => Step.Done(Cause.Other(Option(expired.getCause)))

  private def stepMaxRetry(
      http: HttpMaxRetryException,
      seen: IdentityHashMap[Throwable, java.lang.Boolean],
  ): Step =
    findNextUnwrappable(http.getCause, seen) match
      case Some(nested) => Step.Unwrap(nested)
      case None =>
        val cause = validStatus(Option(http.response).map(_.statusCode)) match
          case Some(code) => Cause.Status(code, http)
          case None       => Cause.Other(Option(http.getCause))
        Step.Done(cause)

  private def stepHttpException(
      http: HttpException,
      seen: IdentityHashMap[Throwable, java.lang.Boolean],
  ): Step =
    validStatus(http.statusCode) match
      case Some(code) => Step.Done(Cause.Status(code, http))
      case None =>
        findNextUnwrappable(http.getCause, seen) match
          case Some(nested) => Step.Unwrap(nested)
          case None         => Step.Done(Cause.Other(Some(http)))

  private def findNextUnwrappable(
      cause: Throwable,
      seen: IdentityHashMap[Throwable, java.lang.Boolean],
  ): Option[Throwable] =
    findInCauseChain(cause)(candidate => !seen.containsKey(candidate) && isUnwrappable(candidate))

  private def isUnwrappable(cause: Throwable): Boolean =
    cause match
      case _: IOException | _: TimeoutException | _: HttpMaxRetryException | _: HttpException |
          _: Retry.MaxRetryException =>
        true
      case _ => false

  private def closeResponseOf(error: Throwable): Unit =
    error match
      case http: HttpMaxRetryException => Option(http.response).foreach(r => closeContent(r.content))
      case http: HttpException         => http.response.foreach(r => closeContent(r.content))
      case _                           => ()

  private def validStatus(status: Option[Int]): Option[Int] =
    status.filter(ScrapeFailure.isUpstreamErrorStatus)
