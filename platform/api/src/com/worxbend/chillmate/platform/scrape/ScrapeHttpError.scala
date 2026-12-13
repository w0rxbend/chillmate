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

  def classify(error: Throwable): Cause =
    val seen = new IdentityHashMap[Throwable, java.lang.Boolean]()

    @tailrec
    def unwrap(current: Throwable): Cause =
      if current == null || seen.put(current, java.lang.Boolean.TRUE) != null then
        Cause.Other(None)
      else
        current match
          case interrupted: InterruptedException =>
            Cause.Interrupted(interrupted)
          case transport @ (_: IOException | _: TimeoutException) =>
            Cause.Transport(transport)
          case expired: Retry.MaxRetryException =>
            unwrap(expired.getCause)
          case http: HttpMaxRetryException =>
            http.getCause match
              case cause @ (_: InterruptedException | _: IOException | _: TimeoutException |
                  _: HttpMaxRetryException | _: HttpException | _: Retry.MaxRetryException) =>
                unwrap(cause)
              case other =>
                validStatus(Option(http.response).map(_.statusCode)) match
                  case Some(code) => Cause.Status(code, http)
                  case None       => Cause.Other(Option(other))
          case http: HttpException =>
            http.getCause match
              case interrupted: InterruptedException =>
                Cause.Interrupted(interrupted)
              case cause =>
                validStatus(http.statusCode) match
                  case Some(code) => Cause.Status(code, http)
                  case None =>
                    cause match
                      case nested @ (_: HttpException | _: HttpMaxRetryException | _: Retry.MaxRetryException) =>
                        unwrap(nested)
                      case _ => Cause.Other(Some(http))
          case other =>
            Cause.Other(Some(other))

    unwrap(error)

  def closeErrorResponses(error: Throwable): Unit =
    val seen = new IdentityHashMap[Throwable, java.lang.Boolean]()

    @tailrec
    def walk(current: Throwable): Unit =
      if current != null && seen.put(current, java.lang.Boolean.TRUE) == null then
        current match
          case http: HttpMaxRetryException =>
            Option(http.response).foreach(r => closeContent(r.content))
          case http: HttpException =>
            http.response.foreach(r => closeContent(r.content))
          case _ => ()
        walk(current.getCause)

    walk(error)

  def closeContent(content: HttpContent): Unit =
    content match
      case stream: HttpContent.StreamContent =>
        try Option(stream.openStream).foreach(_.close())
        catch
          case NonFatal(_) => () // Discard close errors on an already-rejected response stream.
      case _ => ()

  private def validStatus(status: Option[Int]): Option[Int] =
    status.filter(ScrapeFailure.isUpstreamErrorStatus)
