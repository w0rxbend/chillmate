package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** Entry point. The sections mount in #sections, after the page title. */
object PanelApp:
  def main(args: Array[String]): Unit =
    Option(dom.document.getElementById("sections")).foreach { container =>
      val store = ScreenStore(Screen.start(PanelHash.read(dom.window.location.hash)))
      PanelController(container, store).start()
    }
