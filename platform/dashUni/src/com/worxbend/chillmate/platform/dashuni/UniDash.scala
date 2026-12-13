package com.worxbend.chillmate.platform.dashuni

import com.worxbend.chillmate.platform.dash.ApiClient
import com.worxbend.chillmate.platform.dash.DashView
import com.worxbend.chillmate.platform.dash.OriginChoice

import wvlet.uni.cli.Terminal
import wvlet.uni.cli.TerminalIO
import wvlet.uni.cli.Tint
import wvlet.uni.cli.launcher.Launcher
import wvlet.uni.http.HttpSyncClient

import scala.util.Using

/** Launcher plus a tinted screen. https://wvlet.org/uni/cli/launcher
  * Launcher.execute returns null after it prints --help.
  */
object UniDash:
  def main(args: Array[String]): Unit =
    Option(Launcher.execute[DashCommand](OriginChoice.withDefault(args))).foreach { command =>
      runCommand(TerminalIO.default, command.base, ApiClient.open, heading)
    }

  private[dashuni] def runCommand(
      io: TerminalIO,
      rawOrigin: String,
      openClient: () => HttpSyncClient,
      tintTitle: String => String
  ): Unit =
    OriginChoice.parse(rawOrigin) match
      case Left(failure) =>
        DashSession.run(io, () => DashView.Failed(failure), tintTitle)
      case Right(origin) =>
        Using.resource(openClient()) { client =>
          DashSession.run(io, () => ApiClient.load(client, origin), tintTitle)
        }

  private def heading(line: String): String =
    if Terminal.supportsColor then Tint.cyan.bold(line) else line
