package com.worxbend.chillmate.platform.dashuni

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
    else
      io.write(DashText.text(safeLoad(load)) + "\n")
      io.flush()

  private def safeLoad(load: () => DashView): DashView =
    try load()
    catch case NonFatal(defect) => DashView.fromDefect(defect)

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
      val primary =
        try
          io.write(HideCursor)
          paint(safeLoad(load))
          val _ = io.readInput(onKey).run()
          None
        catch case error: Throwable => Some(error)
      restoreTerminal(primary)
      primary.foreach(throw _)

    private def restoreTerminal(primary: Option[Throwable]): Unit =
      val clearedInterrupt = Thread.interrupted()
      val restoreInterrupt = clearedInterrupt || primary.exists {
        case _: InterruptedException => true
        case _                       => false
      }
      val failure =
        try
          val steps: Vector[() => Unit] = Vector(
            () => io.write(ShowCursor),
            () => io.exitRawMode(),
            () => io.flush()
          )
          steps.foldLeft(primary)(runCleanupStep)
        finally
          if restoreInterrupt then Thread.currentThread().interrupt()
      if primary.isEmpty then failure.foreach(throw _)

    private def runCleanupStep(failure: Option[Throwable], step: () => Unit): Option[Throwable] =
      try
        step()
        failure
      catch case NonFatal(cleanupError) => recordCleanupError(failure, cleanupError)

    private def recordCleanupError(failure: Option[Throwable], cleanupError: Throwable): Option[Throwable] =
      failure match
        case Some(first) =>
          if cleanupError ne first then first.addSuppressed(cleanupError)
          failure
        case None => Some(cleanupError)

    private def onKey(bytes: Array[Byte]): Boolean =
      if bytes.isEmpty then false
      else
        val keys = decoder.feed(bytes)
        val quit = keys.exists(isQuit)
        if !quit && keys.exists(isReload) then paint(safeLoad(load))
        !quit

    private def paint(view: DashView): Unit =
      io.write(ClearHome + tintFirst(withKeys(view), tintTitle))
      io.flush()
