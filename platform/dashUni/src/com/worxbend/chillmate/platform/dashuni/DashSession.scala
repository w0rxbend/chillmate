package com.worxbend.chillmate.platform.dashuni

import com.worxbend.chillmate.platform.dash.DashText
import com.worxbend.chillmate.platform.dash.DashView

import wvlet.uni.cli.Key
import wvlet.uni.cli.KeyDecoder
import wvlet.uni.cli.TerminalIO

/** Key-driven screen on TerminalIO. q quits. r reloads.
  * https://wvlet.org/uni/cli/line-reader#terminal-access
  */
object DashSession:
  private val ClearHome: String = "\u001b[2J\u001b[H"
  private val HideCursor: String = "\u001b[?25l"
  private val ShowCursor: String = "\u001b[?25h"
  private val Keys: String = "q quit    r reload"

  def run(io: TerminalIO, load: () => DashView, tintTitle: String => String): Unit =
    if io.isTTY then Screen(io, load, tintTitle).loop() else write(io, DashText.text(load()), tintTitle)

  private def write(io: TerminalIO, body: String, tintTitle: String => String): Unit =
    io.write(tintFirst(body, tintTitle))
    io.flush()

  private def tintFirst(body: String, tintTitle: String => String): String =
    val split = body.indexOf('\n')
    if split < 0 then tintTitle(body) else tintTitle(body.take(split)) + body.drop(split)

  private def withKeys(view: DashView): String = DashText.text(view) + "\n\n" + Keys

  private def isQuit(key: Key): Boolean = key == Key.char('q') || key == Key.char('Q')

  private def isReload(key: Key): Boolean = key == Key.char('r') || key == Key.char('R')

  private final class Screen(io: TerminalIO, load: () => DashView, tintTitle: String => String):
    private val decoder = KeyDecoder()

    def loop(): Unit =
      io.enterRawMode()
      try
        io.write(HideCursor)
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

    private def paint(view: DashView): Unit =
      write(io, ClearHome + withKeys(view), tintTitle)
