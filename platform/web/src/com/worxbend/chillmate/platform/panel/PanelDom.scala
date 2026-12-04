package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** Small DOM builders. Each control carries a key, so focus can return to it after a repaint. */
private[panel] object PanelDom:
  private val KeyAttribute: String = "data-key"

  def element(tag: String): dom.Element = dom.document.createElement(tag)

  def text(tag: String, value: String): dom.Element =
    val node = element(tag)
    node.textContent = value
    node

  def liveStatus(): dom.Element =
    val node = element("p")
    node.setAttribute("role", "status")
    node.setAttribute("aria-live", "polite")
    node

  def button(title: String, intent: Intent, send: Intent => Unit): dom.Element =
    val node = text("button", title)
    node.setAttribute("type", "button")
    node.setAttribute(KeyAttribute, keyOf(intent))
    node.addEventListener("click", (_: dom.Event) => send(intent))
    node

  def markedCurrent(node: dom.Element): dom.Element =
    node.setAttribute("aria-current", "true")
    node

  def radio(name: String, value: String, intent: Intent, send: Intent => Unit): dom.Element =
    val input = element("input")
    input.setAttribute("type", "radio")
    input.setAttribute("name", name)
    input.setAttribute("value", value)
    input.setAttribute(KeyAttribute, keyOf(intent))
    input.addEventListener("change", (_: dom.Event) => send(intent))
    input

  def markedChecked(input: dom.Element): dom.Element =
    input.setAttribute("checked", "checked")
    input

  /** Replaces the children only when the list of nodes changed, so kept nodes stay in place. */
  def showOnly(container: dom.Element, nodes: Vector[dom.Element]): Unit =
    val children = container.children
    val current = Vector.tabulate(children.length)(children(_))
    val unchanged = current.length == nodes.length && current.zip(nodes).forall(_ eq _)
    if !unchanged then container.replaceChildren(nodes*)

  def focusedKey(): Option[String] =
    Option(dom.document.activeElement).flatMap(node => Option(node.getAttribute(KeyAttribute)))

  def refocus(container: dom.Element, key: String): Unit =
    val keyed = container.querySelectorAll(s"[$KeyAttribute]")
    Vector
      .tabulate(keyed.length)(keyed(_))
      .collectFirst { case node: dom.HTMLElement if node.getAttribute(KeyAttribute) == key => node }
      .foreach(_.focus())

  /** The intent text names the control: the same action on the next paint has the same key. */
  private def keyOf(intent: Intent): String = intent.toString
