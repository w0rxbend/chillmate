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

import java.util.concurrent.atomic.AtomicLong
import scala.util.Using

/** Full-screen dashboard. q quits. r reloads off the render thread.
  * https://worxbend.github.io/glyphora/getting-started/
  * import io.worxbend.tui.dsl.* is the documented application import.
  */
final class GlyphDash(load: () => DashView) extends TuiApp:
  private val shown = Signal(DashView.Loading)(using SignalEquality.standard[DashView])
  private val generation = new AtomicLong(0L)

  override def bindings: KeyBindings =
    KeyBindings(
      binding("q", "quit")(quit()),
      binding("r", "reload")(reload()),
    )

  override def onStart(): Unit = reload()

  def view(using ReactiveScope, Theme): Element =
    val rows = DashText.lines(shown.get).map(line => text(line))
    scaffold(statusBar = Some(statusBar(bindings))) {
      panel(DashText.Title)(rows*).rounded
    }

  /** ApiClient.load returns network failures as values, so a throwable here is a defect, not an outage. */
  private def reload(): Unit =
    val token = generation.incrementAndGet()
    Async.runCatching(loadIfCurrent(token)) { outcome =>
      if generation.get() == token then
        outcome match
          case Right(Some(next)) => shown.set(next)
          case Right(None)       => ()
          case Left(defect)      => shown.set(DashView.Failed(DashFailure.Defect(defect.getClass.getSimpleName)))
    }

  private def loadIfCurrent(token: Long): Option[DashView] =
    if generation.get() == token then Some(load()) else None

object GlyphDash:
  def main(args: Array[String]): Unit =
    val origin = OriginChoice.pick(args)
    val outcome = Using.resource(ApiClient.open()) { client =>
      val app = GlyphDash(() => ApiClient.load(client, origin))
      app.run()
    }
    outcome match
      case Left(error) =>
        System.err.println(s"glyphora: $error")
        sys.exit(1)
      case Right(_) => ()
