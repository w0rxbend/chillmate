package chillmate.platform.unicli

import chillmate.platform.board.BoardFrame
import chillmate.platform.board.BoardView

import wvlet.uni.cli.Key
import wvlet.uni.cli.KeyDecoder
import wvlet.uni.cli.TerminalIO

/** Key-driven screen on TerminalIO. q quits. r reloads.
  * https://wvlet.org/uni/cli/line-reader#terminal-access
  */
object DashSession:
  val ClearHome: String = "\u001b[2J\u001b[H"
  val HideCursor: String = "\u001b[?25l"
  val ShowCursor: String = "\u001b[?25h"

  def run(io: TerminalIO, load: () => BoardView, title: String => String): Unit =
    if io.isTTY then Screen(io, load, title).loop() else write(io, BoardFrame.text(load()), title)

  private def write(io: TerminalIO, body: String, title: String => String): Unit =
    io.write(tintFirst(body, title))
    io.flush()

  private def tintFirst(body: String, title: String => String): String =
    val split = body.indexOf('\n')
    if split < 0 then title(body) else title(body.take(split)) + body.drop(split)

  private def isQuit(key: Key): Boolean = key == Key.char('q') || key == Key.char('Q')

  private def isReload(key: Key): Boolean = key == Key.char('r') || key == Key.char('R')

  private final class Screen(io: TerminalIO, load: () => BoardView, title: String => String):
    private val decoder = KeyDecoder()

    def loop(): Unit =
      io.enterRawMode()
      io.write(HideCursor)
      try
        paint(load())
        io.readInput(onKey).run()
      finally
        io.write(ShowCursor)
        io.exitRawMode()
        io.flush()

    private def onKey(bytes: Array[Byte]): Boolean =
      if bytes.isEmpty then false
      else
        val keys = decoder.feed(bytes)
        val quit = keys.exists(isQuit)
        if !quit && keys.exists(isReload) then paint(load())
        !quit

    private def paint(view: BoardView): Unit =
      write(io, ClearHome + BoardFrame.withKeys(view), title)
