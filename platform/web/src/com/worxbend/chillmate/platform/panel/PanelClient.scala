package com.worxbend.chillmate.platform.panel

import java.io.IOException
import scala.annotation.tailrec
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.scalajs.js
import scala.util.control.NonFatal
import wvlet.uni.http.Http
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.rx.OnCompletion
import wvlet.uni.rx.OnFailure
import wvlet.uni.rx.OnNext
import wvlet.uni.rx.Rx
import wvlet.uni.rx.RxRunner
import wvlet.uni.weaver.Weaver

/** A request that did not give a usable document: the HTTP status when there was one. */
private[panel] final case class LoadFailure(status: Option[Int])

/** Sends GET requests to the API on this origin.
  * MaxRetries states the Uni default on purpose. Uni's fetch channel on Scala.js does not apply
  * the connect or read timeout, so none is set here.
  */
private[panel] object PanelClient:
  private val MaxRetries: Int = 3
  private[panel] val MaxRows: Int = 20000
  private[panel] val MaxPages: Int = 200
  private val client = Http.client.withMaxRetry(MaxRetries).newAsyncClient

  def get[A](url: String)(using Weaver[A]): Future[Either[LoadFailure, A]] =
    getWith(client.send, url)

  private[panel] def getWith[A](send: Request => Rx[Response], url: String)(using
      Weaver[A]
  ): Future[Either[LoadFailure, A]] =
    val outcome = Promise[Either[LoadFailure, A]]()
    def completeFailure(error: Throwable): Unit = complete(outcome, Left(LoadFailure(statusOf(error))))
    try
      val stream = send(Request.get(url).withAccept("application/json"))
        .map(response => complete(outcome, decodeResponse[A](response)))
        .recover { case NonFatal(error) => completeFailure(error) }
      RxRunner.runOnce(stream) {
        case OnCompletion               => complete(outcome, Left(LoadFailure(None)))
        case OnFailure(NonFatal(error)) => completeFailure(error)
        case OnFailure(fatal)           => val _ = outcome.tryFailure(fatal)
        case OnNext(_)                  => ()
      }
    catch case NonFatal(error) => completeFailure(error)
    outcome.future

  private def complete[A](promise: Promise[A], value: A): Unit =
    val _ = promise.trySuccess(value)

  /** Follows distinct non-empty next_page_token values until the list ends, a page is empty,
    * a token repeats, MaxRows rows arrive, or MaxPages pages are read.
    */
  def all[A, P <: WirePage[A]: Weaver](url: Option[String] => String)(using
      ExecutionContext
  ): Future[Either[LoadFailure, Vector[A]]] =
    allWith[A, P](token => get[P](url(token)))

  private[panel] def allWith[A, P <: WirePage[A]](
      fetch: Option[String] => Future[Either[LoadFailure, P]],
      maxRows: Int = MaxRows,
      maxPages: Int = MaxPages,
  )(using ExecutionContext): Future[Either[LoadFailure, Vector[A]]] =
    def shouldContinue(page: P, seen: Set[String], totalRows: Int, pagesRead: Int): Boolean =
      page.next_page_token.exists { pageToken =>
        pageToken.nonEmpty && page.rowsOnPage.nonEmpty && !seen.contains(pageToken) &&
          totalRows < maxRows && pagesRead < maxPages
      }

    def from(
        token: Option[String],
        rows: Vector[A],
        seen: Set[String],
        pages: Int,
    ): Future[Either[LoadFailure, Vector[A]]] =
      fetch(token).flatMap {
        case Left(failure) => Future.successful(Left(failure))
        case Right(page) =>
          val next = rows ++ page.rowsOnPage
          val nextPages = pages + 1
          if shouldContinue(page, seen, next.length, nextPages) then
            val nextToken = page.next_page_token
            from(nextToken, next, seen ++ nextToken, nextPages)
          else Future.successful(Right(next))
      }
    from(None, Vector.empty, Set.empty, 0)

  private def decodeResponse[A](response: Response)(using Weaver[A]): Either[LoadFailure, A] =
    if response.statusCode != 200 then Left(LoadFailure(Some(response.statusCode)))
    else response.contentAsString.flatMap(decode[A]).toRight(LoadFailure(None))

  private def decode[A](text: String)(using Weaver[A]): Option[A] =
    try Some(Weaver.fromJson[A](text))
    catch case NonFatal(_) => None

  @tailrec
  private def statusOf(error: Throwable): Option[Int] =
    error match
      case http: HttpException => http.statusCode.filter(_ > 0)
      case http: HttpMaxRetryException =>
        http.getCause match
          case _: js.JavaScriptException | _: IOException    => None
          case inner: HttpException                          => statusOf(inner)
          case inner: HttpMaxRetryException if inner ne http => statusOf(inner)
          case _                                             => Option(http.response).map(_.statusCode).filter(_ > 0)
      case _ => None
