package chillmate.platform.unicli

import chillmate.platform.board.OriginChoice
import chillmate.platform.board.PlatformRead

import wvlet.uni.cli.Terminal
import wvlet.uni.cli.TerminalIO
import wvlet.uni.cli.Tint
import wvlet.uni.cli.launcher.Launcher

/** Launcher plus a tinted screen. https://wvlet.org/uni/cli/launcher
  * Launcher.execute returns null after it prints --help.
  */
object UniDash:
  def main(args: Array[String]): Unit =
    val supplied = if args.isEmpty then Array(OriginChoice.DefaultOrigin) else args
    val parsed = Launcher.execute[DashCommand](supplied)
    if parsed != null then DashSession.run(TerminalIO.default, () => PlatformRead.load(parsed.base), heading)

  private def heading(line: String): String =
    if Terminal.supportsColor then Tint.cyan.bold(line) else line
