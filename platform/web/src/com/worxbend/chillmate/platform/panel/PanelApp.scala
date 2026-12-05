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
    PageShell.find().foreach { shell =>
      if dom.document.body.getAttribute("data-view") == "tv" then TvPage(shell).start()
      else sheetSlots().foreach(DashPage(shell, _).start())
    }

  private def sheetSlots(): Option[SheetSlots] =
    for
      dialog <- Option(dom.document.getElementById("sheet")).collect { case found: dom.html.Dialog => found }
      live <- Option(dom.document.getElementById("sheet-live"))
      chart <- Option(dom.document.getElementById("sheet-chart"))
    yield SheetSlots(dialog, live, chart)
