package com.worxbend.chillmate.platform.panel

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.util.control.NonFatal
import wvlet.uni.http.Http
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.Request
import wvlet.uni.weaver.Weaver

/** A request that did not give a usable document: the HTTP status when there was one. */
private[panel] final case class LoadFailure(status: Option[Int])

/** Sends GET requests to the API on this origin.
  * MaxRetries states the Uni default on purpose. Uni's fetch channel on Scala.js does not apply
  * the connect or read timeout, so none is set here.
  */
private[panel] object PanelClient:
  private val MaxRetries: Int = 3
  private val client = Http.client.withMaxRetry(MaxRetries).newAsyncClient

  def get[A](url: String)(using Weaver[A]): Future[Either[LoadFailure, A]] =
    val outcome = Promise[Either[LoadFailure, A]]()
    client
      .send(Request.get(url).withAccept("application/json"))
      .map { response =>
        outcome.trySuccess(response.contentAsString.flatMap(decode[A]).toRight(LoadFailure(None)))
        ()
      }
      .recover { case error =>
        outcome.trySuccess(Left(LoadFailure(statusOf(error))))
        ()
      }
      .run(_ => ())
    outcome.future

  /** Follows next_page_token until the list ends or MaxRows rows have arrived. */
  def all[A, P <: WirePage[A]: Weaver](url: Option[String] => String)(using
      ExecutionContext
  ): Future[Either[LoadFailure, Vector[A]]] =
    val MaxRows = 20000
    def from(token: Option[String], rows: Vector[A]): Future[Either[LoadFailure, Vector[A]]] =
      get[P](url(token)).flatMap {
        case Left(failure) => Future.successful(Left(failure))
        case Right(page) =>
          val next = rows ++ page.rowsOnPage
          page.next_page_token match
            case Some(pageToken) if next.length < MaxRows => from(Some(pageToken), next)
            case _                                        => Future.successful(Right(next))
      }
    from(None, Vector.empty)

  private def decode[A](text: String)(using Weaver[A]): Option[A] =
    try Some(Weaver.fromJson[A](text))
    catch case NonFatal(_) => None

  private def statusOf(error: Throwable): Option[Int] =
    error match
      case http: HttpException         => http.statusCode
      case http: HttpMaxRetryException => Some(http.statusCode)
      case _                           => None
