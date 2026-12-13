package com.worxbend.chillmate.platform.http

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import scala.util.control.NonFatal
import wvlet.uni.http.Http
import wvlet.uni.http.HttpServer
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.rx.Cancelable
import wvlet.uni.rx.OnCompletion
import wvlet.uni.rx.OnFailure
import wvlet.uni.rx.OnNext
import wvlet.uni.rx.Rx
import wvlet.uni.rx.RxRunner

/** Low-level Rx readiness, binding, and suppression helpers for wvlet.uni HttpServer. */
private[http] object ServerReadiness:
  private val BindTimeoutMessage = "The server did not bind."

  def startHttpServer(listenPort: Int, handler: Request => Response): HttpServer =
    Http.server
      .withHost(PlatformServer.LoopbackHost)
      .withPort(listenPort)
      .withRxHandler(request => Rx.single(handler(request)))
      .start()

  def awaitReady(server: HttpServer, timeout: Long, unit: TimeUnit): Unit =
    try subscribeAndAwait(server, timeout, unit)
    catch
      case interrupted: InterruptedException =>
        try stopSuppressing(server, interrupted)
        finally Thread.currentThread().interrupt()
        throw interrupted
      case other: Throwable =>
        stopSuppressing(server, other)
        throw other

  def subscribeAndAwait(server: HttpServer, timeout: Long, unit: TimeUnit): Unit =
    val latch = new CountDownLatch(1)
    val bindFailure = new AtomicReference[Option[Throwable]](None)
    val subscription = RxRunner.runOnce(server.whenReady) {
      case OnNext(_) =>
        latch.countDown()
      case OnFailure(err) =>
        val _ = bindFailure.compareAndSet(None, Some(err))
        latch.countDown()
      case OnCompletion => ()
    }
    try awaitBoundLatch(latch, bindFailure, timeout, unit)
    catch
      case primary: Throwable =>
        cancelSuppressing(subscription, primary)
        throw primary
    subscription.cancel

  def stopSuppressing(server: HttpServer, primary: Throwable): Unit =
    try server.stop()
    catch case NonFatal(secondary) => primary.addSuppressed(secondary)

  private def awaitBoundLatch(
      latch: CountDownLatch,
      bindFailure: AtomicReference[Option[Throwable]],
      timeout: Long,
      unit: TimeUnit,
  ): Unit =
    if !latch.await(timeout, unit) then throw new IllegalStateException(BindTimeoutMessage)
    bindFailure.get() match
      case Some(failure) => throw failure
      case None          => ()

  private def cancelSuppressing(subscription: Cancelable, primary: Throwable): Unit =
    try subscription.cancel
    catch case NonFatal(secondary) => primary.addSuppressed(secondary)
