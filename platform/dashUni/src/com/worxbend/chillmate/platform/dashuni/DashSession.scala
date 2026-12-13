package com.worxbend.chillmate.platform.dashuni

import com.worxbend.chillmate.platform.dash.DashFailure
import com.worxbend.chillmate.platform.dash.DashText
import com.worxbend.chillmate.platform.dash.DashView

import wvlet.uni.cli.Key
import wvlet.uni.cli.KeyDecoder
import wvlet.uni.cli.TerminalIO

import scala.util.control.NonFatal

/** Key-driven screen on TerminalIO. q quits. r reloads.
  * https://wvlet.org/uni/cli/line-reader#terminal-access
  */
object DashSession:
  private val ClearHome: String = "\u001b[2J\u001b[H"
  private val HideCursor: String = "\u001b[?25l"
  private val ShowCursor: String = "\u001b[?25h"
  private val Keys: String = "q quit    r reload"

  def run(io: TerminalIO, load: () => DashView, tintTitle: String => String): Unit =
    if io.isTTY then Screen(io, load, tintTitle).loop()
    else write(io, "", DashText.text(safeLoad(load)) + "\n", tintTitle)

  private def safeLoad(load: () => DashView): DashView =
    try load()
    catch
      case NonFatal(defect) => DashView.Failed(DashFailure.Defect(defect.getClass.getSimpleName))

  private def write(io: TerminalIO, prefix: String, body: String, tintTitle: String => String): Unit =
    io.write(prefix + tintFirst(body, tintTitle))
    io.flush()

  private def tintFirst(body: String, tintTitle: String => String): String =
    val split = body.indexOf('\n')
    if split < 0 then tintTitle(body) else tintTitle(body.take(split)) + body.drop(split)

  private def withKeys(view: DashView): String = DashText.text(view) + "\n\n" + Keys

  private def isQuit(key: Key): Boolean =
    key match
      case Key.Char(cp)                    => cp == 'q' || cp == 'Q'
      case Key.Ctrl('c' | 'C' | 'd' | 'D') => true
      case _                               => false

  private def isReload(key: Key): Boolean = key == Key.char('r') || key == Key.char('R')

  private final class Screen(io: TerminalIO, load: () => DashView, tintTitle: String => String):
    private val decoder = KeyDecoder()

    def loop(): Unit =
      io.enterRawMode()
      var primary: Option[Throwable] = None
      try
        io.write(HideCursor)
        paint(safeLoad(load))
        io.readInput(onKey).run()
      catch
        case error: Throwable =>
          primary = Some(error)
          throw error
      finally restoreTerminal(primary)

    private def restoreTerminal(primary: Option[Throwable]): Unit =
      var failure = primary
      def runStep(step: () => Unit): Unit =
        try step()
        catch
          case NonFatal(cleanupError) =>
            failure match
              case Some(first) => first.addSuppressed(cleanupError)
              case None        => failure = Some(cleanupError)

      runStep(() => io.write(ShowCursor))
      runStep(() => io.exitRawMode())
      runStep(() => io.flush())
      if primary.isEmpty then failure.foreach(throw _)

    private def onKey(bytes: Array[Byte]): Boolean =
      if bytes.isEmpty then false
      else
        val keys = decoder.feed(bytes)
        val quit = keys.exists(isQuit)
        if !quit && keys.exists(isReload) then paint(safeLoad(load))
        !quit

    private def paint(view: DashView): Unit =
      write(io, ClearHome, withKeys(view), tintTitle)
