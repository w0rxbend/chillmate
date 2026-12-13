package com.worxbend.chillmate.platform.http

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec
import scala.util.control.NonFatal
import wvlet.uni.http.HttpServer
import wvlet.uni.http.Request
import wvlet.uni.http.Response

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
      () => ServerReadiness.startHttpServer(listenPort, handler),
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
    try ServerReadiness.subscribeAndAwait(server, bindTimeout, bindTimeoutUnit)
    catch
      case interrupted: InterruptedException =>
        try
          val _ = abortOwnedStart(server, ready, interrupted)
        finally Thread.currentThread().interrupt()
        throw interrupted
      case failure: Throwable =>
        abortOwnedStart(server, ready, failure) match
          case AbortOutcome.ClosedByPeer => throwClosedFailure(failure)
          case AbortOutcome.RolledBack   => throw failure

    promoteRunning(server, ready)

  private def abortOwnedStart(server: HttpServer, ready: CountDownLatch, failure: Throwable): AbortOutcome =
    classifyStartFailure(server, ready) match
      case FailureOutcome.Rollback(stopped) => rollbackOwnedStart(server, ready, stopped, failure)
      case FailureOutcome.Closed =>
        // close() transitioned Starting -> Closing and already owns server.stop() and ready.countDown().
        AbortOutcome.ClosedByPeer
      case FailureOutcome.Detached =>
        ready.countDown()
        AbortOutcome.RolledBack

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
  ): AbortOutcome =
    try
      ServerReadiness.stopSuppressing(server, failure)
      completeRollback(stopped, ready)
    catch
      case fatal: Throwable =>
        val _ = completeRollback(stopped, ready)
        throw fatal

  private def completeRollback(stopped: CountDownLatch, ready: CountDownLatch): AbortOutcome =
    val outcome = finishRollbackTransition(stopped)
    stopped.countDown()
    ready.countDown()
    outcome

  private def finishRollbackTransition(stopped: CountDownLatch): AbortOutcome =
    gate.synchronized {
      state.get match
        case Lifecycle.RollingBack(_, current) if current eq stopped =>
          state.set(Lifecycle.Idle)
          AbortOutcome.RolledBack
        case Lifecycle.Closing(current) if current eq stopped =>
          state.set(Lifecycle.Closed)
          AbortOutcome.ClosedByPeer
        case Lifecycle.Closed =>
          AbortOutcome.ClosedByPeer
        case Lifecycle.Idle | Lifecycle.Starting(_, _) | Lifecycle.RollingBack(_, _) | Lifecycle.Running(_) |
            Lifecycle.Closing(_) =>
          AbortOutcome.RolledBack
    }

  private def promoteRunning(server: HttpServer, ready: CountDownLatch): Unit =
    val outcome = gate.synchronized {
      state.get match
        case Lifecycle.Starting(current, _) if current eq server =>
          state.set(Lifecycle.Running(server))
          PromoteOutcome.Promoted
        case Lifecycle.Closing(_) | Lifecycle.Closed =>
          PromoteOutcome.ClosedByPeer
        case Lifecycle.Idle | Lifecycle.Starting(_, _) | Lifecycle.RollingBack(_, _) | Lifecycle.Running(_) =>
          PromoteOutcome.Detached
    }
    outcome match
      case PromoteOutcome.Promoted =>
        ready.countDown()
      case PromoteOutcome.ClosedByPeer =>
        // close() transitioned Starting -> Closing and already owns server.stop() and ready.countDown().
        throw new IllegalStateException(ClosedMessage)
      case PromoteOutcome.Detached =>
        val closedError = new IllegalStateException(ClosedMessage)
        try ServerReadiness.stopSuppressing(server, closedError)
        finally ready.countDown()
        throw closedError

  private def throwClosedFailure(failure: Throwable): Nothing =
    failure match
      case NonFatal(nonFatal) => throw new IllegalStateException(ClosedMessage, nonFatal)
      case fatal              => throw fatal
end ServerLifecycle

private[http] object ServerLifecycle:
  private val ClosedMessage = "The server is closed."
  private val NotStartedMessage = "The server is not started."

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

  private enum AbortOutcome:
    case ClosedByPeer
    case RolledBack

  private enum PromoteOutcome:
    case Promoted
    case ClosedByPeer
    case Detached

  private[http] def withBinder(
      bindServer: () => HttpServer,
      timeout: Long,
      unit: TimeUnit,
  ): ServerLifecycle =
    new ServerLifecycle(bindServer, timeout, unit)
