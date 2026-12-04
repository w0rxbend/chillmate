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

/** Full-screen dashboard. q quits. r reloads off the render thread.
  * https://worxbend.github.io/glyphora/getting-started/
  * import io.worxbend.tui.dsl.* is the documented application import.
  */
class GlyphDash(load: () => DashView) extends TuiApp:
  private val shown = Signal(DashView.Loading)(using SignalEquality.standard[DashView])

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
    Async.runCatching(load()) {
      case Right(next)  => shown.set(next)
      case Left(defect) => shown.set(DashView.Failed(DashFailure.Defect(defect.getClass.getSimpleName)))
    }

object GlyphDash:
  def main(args: Array[String]): Unit =
    val app = GlyphDash(() => ApiClient.load(OriginChoice.pick(args)))
    app.run() match
      case Left(error) =>
        System.err.println(s"glyphora: $error")
        sys.exit(1)
      case Right(_) => ()
