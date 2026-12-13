package com.worxbend.chillmate.platform.http

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec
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

/** Concurrency state machine governing HTTP server bind, startup, and shutdown. */
private[http] final class ServerLifecycle private (
    bindServer: () => HttpServer,
    bindTimeout: Long,
    bindTimeoutUnit: TimeUnit,
) extends AutoCloseable:
  import ServerLifecycle.*

  private val state = new AtomicReference[Lifecycle](Lifecycle.Idle)
  private val gate = new Object

  def this(listenPort: Int, handler: Request => Response) =
    this(
      () => ServerLifecycle.startHttpServer(listenPort, handler),
      PlatformServer.BindTimeoutSeconds,
      TimeUnit.SECONDS,
    )

  @tailrec
  def start(): Unit =
    nextStartAction() match
      case StartAction.Closed  => throw new IllegalStateException(ClosedMessage)
      case StartAction.Running => ()
      case StartAction.AwaitPeer(ready) =>
        awaitPeer(ready)
        start()
      case StartAction.AwaitOwned(server, ready) =>
        finishOwnedStart(server, ready)

  def localPort: Int =
    state.get match
      case Lifecycle.Running(server) => server.localPort
      case Lifecycle.Idle | Lifecycle.Starting(_, _) | Lifecycle.RollingBack(_, _) | Lifecycle.Closing(_) |
          Lifecycle.Closed =>
        throw new IllegalStateException(NotStartedMessage)

  def close(): Unit =
    nextCloseAction() match
      case CloseAction.Done                         => ()
      case CloseAction.AwaitStop(stopped)           => awaitStop(stopped)
      case CloseAction.Stop(server, stopped, ready) => executeStop(server, stopped, ready)

  private def nextStartAction(): StartAction =
    gate.synchronized {
      state.get match
        case Lifecycle.Closed | Lifecycle.Closing(_) => StartAction.Closed
        case Lifecycle.Running(_)                    => StartAction.Running
        case Lifecycle.Starting(_, ready)            => StartAction.AwaitPeer(ready)
        case Lifecycle.RollingBack(ready, _)         => StartAction.AwaitPeer(ready)
        case Lifecycle.Idle                          => beginOwnedStart()
    }

  private def beginOwnedStart(): StartAction =
    val ready = new CountDownLatch(1)
    val server = bindServer()
    state.set(Lifecycle.Starting(server, ready))
    StartAction.AwaitOwned(server, ready)

  private def nextCloseAction(): CloseAction =
    gate.synchronized {
      state.get match
        case Lifecycle.Idle =>
          state.set(Lifecycle.Closed)
          CloseAction.Done
        case Lifecycle.Closed =>
          CloseAction.Done
        case Lifecycle.Closing(stopped) =>
          CloseAction.AwaitStop(stopped)
        case Lifecycle.RollingBack(_, stopped) =>
          // Transfer completion ownership to Closing so close() awaits the in-flight rollback stop.
          state.set(Lifecycle.Closing(stopped))
          CloseAction.AwaitStop(stopped)
        case Lifecycle.Running(server) =>
          val stopped = new CountDownLatch(1)
          state.set(Lifecycle.Closing(stopped))
          CloseAction.Stop(server, stopped, ready = None)
        case Lifecycle.Starting(server, ready) =>
          val stopped = new CountDownLatch(1)
          state.set(Lifecycle.Closing(stopped))
          CloseAction.Stop(server, stopped, ready = Some(ready))
    }

  private def executeStop(server: HttpServer, stopped: CountDownLatch, ready: Option[CountDownLatch]): Unit =
    try server.stop()
    finally
      finishClosing(stopped)
      ready.foreach(_.countDown())

  private def finishClosing(stopped: CountDownLatch): Unit =
    gate.synchronized {
      state.get match
        case Lifecycle.Closing(current) if current eq stopped => state.set(Lifecycle.Closed)
        case Lifecycle.Idle | Lifecycle.Starting(_, _) | Lifecycle.RollingBack(_, _) | Lifecycle.Running(_) |
            Lifecycle.Closing(_) | Lifecycle.Closed =>
          ()
    }
    stopped.countDown()

  private def awaitPeer(ready: CountDownLatch): Unit =
    try ready.await()
    catch
      case interrupted: InterruptedException =>
        Thread.currentThread().interrupt()
        throw interrupted

  private def awaitStop(stopped: CountDownLatch): Unit =
    try stopped.await()
    catch case _: InterruptedException => Thread.currentThread().interrupt()

  private def finishOwnedStart(server: HttpServer, ready: CountDownLatch): Unit =
    try ServerLifecycle.subscribeAndAwait(server, bindTimeout, bindTimeoutUnit)
    catch
      case interrupted: InterruptedException =>
        try
          val _ = abortOwnedStart(server, ready, interrupted)
        finally Thread.currentThread().interrupt()
        throw interrupted
      case failure: Throwable =>
        if abortOwnedStart(server, ready, failure) then throwClosedFailure(failure)
        else throw failure

    promoteRunning(server, ready)

  private def abortOwnedStart(server: HttpServer, ready: CountDownLatch, failure: Throwable): Boolean =
    classifyStartFailure(server, ready) match
      case FailureOutcome.Rollback(stopped) => rollbackOwnedStart(server, ready, stopped, failure)
      case FailureOutcome.Closed =>
        ready.countDown()
        true
      case FailureOutcome.Detached =>
        ready.countDown()
        false

  private def classifyStartFailure(server: HttpServer, ready: CountDownLatch): FailureOutcome =
    gate.synchronized {
      state.get match
        case Lifecycle.Starting(current, _) if current eq server =>
          val stopped = new CountDownLatch(1)
          state.set(Lifecycle.RollingBack(ready, stopped))
          FailureOutcome.Rollback(stopped)
        case Lifecycle.Closing(_) | Lifecycle.Closed =>
          FailureOutcome.Closed
        case Lifecycle.Idle | Lifecycle.Starting(_, _) | Lifecycle.RollingBack(_, _) | Lifecycle.Running(_) =>
          FailureOutcome.Detached
    }

  private def rollbackOwnedStart(
      server: HttpServer,
      ready: CountDownLatch,
      stopped: CountDownLatch,
      failure: Throwable,
  ): Boolean =
    try
      ServerLifecycle.stopSuppressing(server, failure)
      completeRollback(stopped, ready)
    catch
      case fatal: Throwable =>
        val _ = completeRollback(stopped, ready)
        throw fatal

  private def completeRollback(stopped: CountDownLatch, ready: CountDownLatch): Boolean =
    val closed = gate.synchronized {
      state.get match
        case Lifecycle.RollingBack(_, current) if current eq stopped =>
          state.set(Lifecycle.Idle)
          false
        case Lifecycle.Closing(current) if current eq stopped =>
          state.set(Lifecycle.Closed)
          true
        case Lifecycle.Closed =>
          true
        case Lifecycle.Idle | Lifecycle.Starting(_, _) | Lifecycle.RollingBack(_, _) | Lifecycle.Running(_) |
            Lifecycle.Closing(_) =>
          false
    }
    stopped.countDown()
    ready.countDown()
    closed

  private def promoteRunning(server: HttpServer, ready: CountDownLatch): Unit =
    val promoted = gate.synchronized {
      state.get match
        case Lifecycle.Starting(current, _) if current eq server =>
          state.set(Lifecycle.Running(server))
          true
        case Lifecycle.Idle | Lifecycle.Starting(_, _) | Lifecycle.RollingBack(_, _) | Lifecycle.Running(_) |
            Lifecycle.Closing(_) | Lifecycle.Closed =>
          false
    }
    if promoted then ready.countDown()
    else
      val closedError = new IllegalStateException(ClosedMessage)
      try ServerLifecycle.stopSuppressing(server, closedError)
      finally ready.countDown()
      throw closedError

  private def throwClosedFailure(failure: Throwable): Nothing =
    failure match
      case interrupted: InterruptedException => throw interrupted
      case NonFatal(nonFatal)                => throw new IllegalStateException(ClosedMessage, nonFatal)
      case fatal                             => throw fatal
end ServerLifecycle

private[http] object ServerLifecycle:
  private val ClosedMessage = "The server is closed."
  private val NotStartedMessage = "The server is not started."
  private val BindTimeoutMessage = "The server did not bind."

  private enum Lifecycle:
    case Idle
    case Starting(server: HttpServer, ready: CountDownLatch)
    case RollingBack(ready: CountDownLatch, stopped: CountDownLatch)
    case Running(server: HttpServer)
    case Closing(stopped: CountDownLatch)
    case Closed

  private enum StartAction:
    case Closed
    case Running
    case AwaitPeer(ready: CountDownLatch)
    case AwaitOwned(server: HttpServer, ready: CountDownLatch)

  private enum CloseAction:
    case Done
    case AwaitStop(stopped: CountDownLatch)
    case Stop(server: HttpServer, stopped: CountDownLatch, ready: Option[CountDownLatch])

  private enum FailureOutcome:
    case Rollback(stopped: CountDownLatch)
    case Closed
    case Detached

  private[http] def withBinder(
      bindServer: () => HttpServer,
      timeout: Long,
      unit: TimeUnit,
  ): ServerLifecycle =
    new ServerLifecycle(bindServer, timeout, unit)

  private def startHttpServer(listenPort: Int, handler: Request => Response): HttpServer =
    Http.server
      .withHost(PlatformServer.LoopbackHost)
      .withPort(listenPort)
      .withRxHandler(request => Rx.single(handler(request)))
      .start()

  private[http] def awaitReady(server: HttpServer, timeout: Long, unit: TimeUnit): Unit =
    try subscribeAndAwait(server, timeout, unit)
    catch
      case interrupted: InterruptedException =>
        try stopSuppressing(server, interrupted)
        finally Thread.currentThread().interrupt()
        throw interrupted
      case other: Throwable =>
        stopSuppressing(server, other)
        throw other

  private def subscribeAndAwait(server: HttpServer, timeout: Long, unit: TimeUnit): Unit =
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

  private def stopSuppressing(server: HttpServer, primary: Throwable): Unit =
    try server.stop()
    catch case NonFatal(secondary) => primary.addSuppressed(secondary)
