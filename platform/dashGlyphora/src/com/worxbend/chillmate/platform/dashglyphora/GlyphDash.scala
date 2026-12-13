package com.worxbend.chillmate.platform.dashglyphora

import com.worxbend.chillmate.platform.dash.ApiClient
import com.worxbend.chillmate.platform.dash.DashFailure
import com.worxbend.chillmate.platform.dash.DashText
import com.worxbend.chillmate.platform.dash.DashView
import com.worxbend.chillmate.platform.dash.OriginChoice

import io.worxbend.tui.dsl.*
import io.worxbend.tui.runtime.Async
import io.worxbend.tui.runtime.Signal
import io.worxbend.tui.runtime.SignalEquality
import io.worxbend.tui.runtime.TaskScope
import wvlet.uni.http.HttpSyncClient

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import scala.util.Using

/** Full-screen dashboard. q quits. r reloads off the render thread.
  * https://worxbend.github.io/glyphora/getting-started/
  * import io.worxbend.tui.dsl.* is the documented application import.
  */
final class GlyphDash(load: () => DashView) extends TuiApp:
  private val shown = Signal(DashView.Loading)(using SignalEquality.standard[DashView])
  private val generation = new AtomicLong(0L)
  private val tasks = new AtomicReference[Option[TaskScope]](None)

  override def bindings: KeyBindings =
    KeyBindings(
      binding("q", "quit")(quit()),
      binding("r", "reload")(reload()),
    )

  override def onStart(): Unit =
    val scope = Async.scope()
    tasks.getAndSet(Some(scope)).foreach(_.close())
    reload()

  override def onStop(): Unit =
    generation.incrementAndGet()
    tasks.getAndSet(None).foreach(_.close())

  def view(using ReactiveScope, Theme): Element =
    val rows = DashText.lines(shown.get).map(line => text(line))
    scaffold(statusBar = Some(statusBar(bindings))) {
      panel(DashText.Title)(rows*).rounded
    }

  /** ApiClient.load returns network failures as values, so a throwable here is a defect, not an outage. */
  private def reload(): Unit =
    tasks.get().foreach { scope =>
      val token = generation.incrementAndGet()
      scope.runCatching(loadIfCurrent(token)) { outcome =>
        if generation.get() == token then
          outcome match
            case Right(Some(next)) => shown.set(next)
            case Right(None)       => ()
            case Left(defect)      => shown.set(DashView.Failed(DashFailure.Defect(defect.getClass.getSimpleName)))
      }
    }

  private def loadIfCurrent(token: Long): Option[DashView] =
    if generation.get() == token then Some(load()) else None

object GlyphDash:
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
    OriginChoice.parse(rawOrigin) match
      case Left(failure) =>
        runApp(GlyphDash(() => DashView.Failed(failure)))
      case Right(origin) =>
        Using.resource(openClient()) { client =>
          runApp(GlyphDash(() => ApiClient.load(client, origin)))
        }
