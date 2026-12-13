package com.worxbend.chillmate.platform.dashuni

import com.worxbend.chillmate.platform.dash.ApiClient
import com.worxbend.chillmate.platform.dash.OriginChoice

import wvlet.uni.cli.Terminal
import wvlet.uni.cli.TerminalIO
import wvlet.uni.cli.Tint
import wvlet.uni.cli.launcher.Launcher

import scala.util.Using

/** Launcher plus a tinted screen. https://wvlet.org/uni/cli/launcher
  * Launcher.execute returns null after it prints --help.
  */
object UniDash:
  def main(args: Array[String]): Unit =
    Option(Launcher.execute[DashCommand](OriginChoice.withDefault(args))).foreach { command =>
      Using.resource(ApiClient.open()) { client =>
        DashSession.run(TerminalIO.default, () => ApiClient.load(client, command.base), heading)
      }
    }

  private def heading(line: String): String =
    if Terminal.supportsColor then Tint.cyan.bold(line) else line
