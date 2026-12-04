package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** One section that stays in the document across paints. Its status line is created once, so a
  * screen reader announces each new sentence.
  */
private[panel] final class SectionSlot(id: SectionId):
  private val status: dom.Element = PanelDom.liveStatus()

  val node: dom.Element =
    val section = PanelDom.element("section")
    section.setAttribute("id", id.domId)
    section.appendChild(PanelDom.text("h2", id.title))
    section.appendChild(status)
    section

  def show(view: SectionView): Unit =
    if view.phase.isLoading then node.setAttribute("aria-busy", "true") else node.removeAttribute("aria-busy")
    say(view.notice)
    dropBody()
    view.body.foreach(node.appendChild)

  private def say(notice: Notice): Unit =
    notice match
      case Notice.Silent =>
        status.removeAttribute("class")
        status.textContent = ""
      case Notice.Note(message) =>
        status.removeAttribute("class")
        status.textContent = message
      case Notice.Fault(message) =>
        status.setAttribute("class", "fault")
        status.textContent = message

  private def dropBody(): Unit =
    Iterator
      .continually(Option(status.nextSibling))
      .takeWhile(_.isDefined)
      .flatten
      .foreach(node.removeChild)
