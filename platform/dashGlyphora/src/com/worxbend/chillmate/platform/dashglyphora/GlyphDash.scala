package com.worxbend.chillmate.platform.dashglyphora

import com.worxbend.chillmate.platform.dash.ApiClient
import com.worxbend.chillmate.platform.dash.DashText
import com.worxbend.chillmate.platform.dash.DashView
import com.worxbend.chillmate.platform.dash.OriginChoice

import io.worxbend.tui.dsl.*
import io.worxbend.tui.runtime.Async
import io.worxbend.tui.runtime.Cancelable
import io.worxbend.tui.runtime.Signal
import io.worxbend.tui.runtime.SignalEquality
import io.worxbend.tui.runtime.TaskScope
import wvlet.uni.http.HttpSyncClient

import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec

/** Full-screen dashboard. q quits. r reloads off the render thread.
  * https://worxbend.github.io/glyphora/getting-started/
  * import io.worxbend.tui.dsl.* is the documented application import.
  */
final class GlyphDash(load: () => DashView) extends TuiApp:
  import GlyphDash.Lifecycle

  private val shown = Signal(DashView.Loading)(using SignalEquality.standard[DashView])
  private val state = new AtomicReference[Lifecycle](Lifecycle.Stopped(0L))

  override def bindings: KeyBindings =
    KeyBindings(
      binding("q", "quit")(quit()),
      binding("r", "reload")(reload()),
    )

  override def onStart(): Unit =
    shown.set(DashView.Loading)
    val freshScope = Async.scope()
    startScope(freshScope).foreach(_.close())
    reload()

  override def onStop(): Unit =
    stopScope().foreach(_.close())

  def view(using ReactiveScope, Theme): Element =
    val rows = DashText.lines(shown.get).map(line => text(line))
    scaffold(statusBar = Some(statusBar(bindings))) {
      panel(DashText.Title)(rows*).rounded
    }

  /** ApiClient.load returns network failures as values, so a throwable here is a defect, not an outage. */
  private def reload(): Unit =
    advanceReload().foreach { (nextToken, scope) =>
      val _: Cancelable = scope.latest("reload")(loadIfCurrent(nextToken))(applyLoadOutcome(nextToken, _))
    }

  @tailrec
  private def startScope(freshScope: TaskScope): Option[TaskScope] =
    val current = state.get()
    val next = Lifecycle.Running(current.token + 1L, freshScope)
    if state.compareAndSet(current, next) then
      current match
        case Lifecycle.Running(_, previous) => Some(previous)
        case Lifecycle.Stopped(_)           => None
    else startScope(freshScope)

  @tailrec
  private def stopScope(): Option[TaskScope] =
    val current = state.get()
    val next = Lifecycle.Stopped(current.token + 1L)
    if state.compareAndSet(current, next) then
      current match
        case Lifecycle.Running(_, scope) => Some(scope)
        case Lifecycle.Stopped(_)        => None
    else stopScope()

  @tailrec
  private def advanceReload(): Option[(Long, TaskScope)] =
    state.get() match
      case Lifecycle.Stopped(_) => None
      case current @ Lifecycle.Running(token, scope) =>
        val nextToken = token + 1L
        if state.compareAndSet(current, Lifecycle.Running(nextToken, scope)) then Some((nextToken, scope))
        else advanceReload()

  private def applyLoadOutcome(token: Long, outcome: Either[Throwable, Option[DashView]]): Unit =
    if isCurrent(token) then
      outcome match
        case Right(Some(next)) => shown.set(next)
        case Right(None)       => ()
        case Left(defect)      => shown.set(DashView.fromDefect(defect))

  private def loadIfCurrent(token: Long): Option[DashView] =
    if isCurrent(token) then Some(load()) else None

  private def isCurrent(token: Long): Boolean =
    state.get() match
      case Lifecycle.Running(currentToken, _) => currentToken == token
      case Lifecycle.Stopped(_)               => false

object GlyphDash:
  private enum Lifecycle:
    case Stopped(token: Long)
    case Running(token: Long, scope: TaskScope)

    def token: Long

  def main(args: Array[String]): Unit =
    val outcome = runForOrigin(OriginChoice.pick(args), ApiClient.open)(_.run())
    outcome match
      case Left(error) =>
        System.err.println(s"glyphora: $error")
        sys.exit(1)
      case Right(_) => ()

  private[dashglyphora] def runForOrigin[A](rawOrigin: String, openClient: () => HttpSyncClient)(
      runApp: GlyphDash => A
  ): A =
    ApiClient.withLoader(rawOrigin, openClient) { load =>
      runApp(GlyphDash(load))
    }
