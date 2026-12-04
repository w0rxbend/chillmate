package chillmate.platform.glyphora

import chillmate.platform.board.BoardFrame
import chillmate.platform.board.BoardView
import chillmate.platform.board.OriginChoice
import chillmate.platform.board.PlatformRead

import io.worxbend.tui.dsl.*
import io.worxbend.tui.runtime.Async
import io.worxbend.tui.runtime.Signal
import io.worxbend.tui.runtime.SignalEquality

/** Full-screen board. q quits. r reloads off the render thread.
  * https://worxbend.github.io/glyphora/getting-started/
  * import io.worxbend.tui.dsl.* is the documented application import.
  */
class GlyphDash(load: () => BoardView) extends TuiApp:
  private val shown = Signal(BoardView.Loading)(using SignalEquality.standard[BoardView])

  override def bindings: KeyBindings =
    KeyBindings(
      binding("q", "quit")(quit()),
      binding("r", "reload")(reload()),
    )

  override def onStart(): Unit = reload()

  def view(using ReactiveScope, Theme): Element =
    val rows = BoardFrame.lines(shown.get).map(line => text(line))
    scaffold(statusBar = Some(statusBar(bindings))) {
      panel("chillmate")(rows*).rounded
    }

  private def reload(): Unit =
    Async.runCatching(load()) {
      case Right(next) => shown.set(next)
      case Left(_)     => shown.set(BoardView.Failed(PlatformRead.Unreachable))
    }

object GlyphDash:
  def main(args: Array[String]): Unit =
    val app = GlyphDash(() => PlatformRead.load(OriginChoice.pick(args)))
    app.run() match
      case Left(error) =>
        System.err.println(s"glyphora: $error")
        sys.exit(1)
      case Right(_) => ()
