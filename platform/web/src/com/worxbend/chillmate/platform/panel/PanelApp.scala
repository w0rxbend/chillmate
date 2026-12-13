package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.concurrent.ExecutionContext
import scala.scalajs.concurrent.JSExecutionContext

/** Entry point. body data-view picks the page: tv for the view-only screen, anything else for
  * the interactive dashboard.
  */
object PanelApp:
  private given ExecutionContext = JSExecutionContext.queue

  def main(args: Array[String]): Unit =
    mount(TvPage(_).start(), DashPage(_, _).start())

  private[panel] def mount(
      startTv: PageShell => Unit,
      startDash: (PageShell, SheetSlots) => Unit,
  ): Unit =
    PageShell.find().foreach { shell =>
      if isTvView then startTv(shell)
      else SheetSlots.find().foreach(startDash(shell, _))
    }

  private def isTvView: Boolean =
    Option(dom.document.body).flatMap(b => Option(b.getAttribute("data-view"))).contains("tv")
