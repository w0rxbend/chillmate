package com.worxbend.chillmate.platform.panel

import scala.util.control.NonFatal
import wvlet.uni.http.Http
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.Request
import wvlet.uni.weaver.Weaver

/** Sends GET requests to the API on this origin.
  * MaxRetries states the Uni default on purpose. Uni's fetch channel on Scala.js does not apply
  * the connect or read timeout, so none is set here.
  */
private[panel] object PanelClient:
  private val MaxRetries: Int = 3
  private val client = Http.client.withMaxRetry(MaxRetries).newAsyncClient

  def get[A](url: String)(onValue: A => Unit, onError: Option[Int] => Unit)(using Weaver[A]): Unit =
    client
      .send(Request.get(url).withAccept("application/json"))
      .map { response =>
        response.contentAsString.flatMap(decode[A]) match
          case Some(value) => onValue(value)
          case None        => onError(None)
      }
      .recover { case error => onError(statusOf(error)) }
      .run(_ => ())

  private def decode[A](text: String)(using Weaver[A]): Option[A] =
    try Some(Weaver.fromJson[A](text))
    catch case NonFatal(_) => None

  private def statusOf(error: Throwable): Option[Int] =
    error match
      case http: HttpException         => http.statusCode
      case http: HttpMaxRetryException => Some(http.statusCode)
      case _                           => None
