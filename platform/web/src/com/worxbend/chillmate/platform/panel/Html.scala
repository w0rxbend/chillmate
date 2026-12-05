package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** Small DOM builders. Text always goes in as textContent, never as markup. */
private[panel] object Html:
  /** Marks a control so focus can return to it after a repaint replaces it. */
  val KeyAttribute: String = "data-key"

  def el(tag: String, css: String): dom.Element =
    val node = dom.document.createElement(tag)
    node.setAttribute("class", css)
    node

  def text(tag: String, css: String, value: String): dom.Element =
    val node = el(tag, css)
    node.textContent = value
    node

  def append(parent: dom.Element, children: dom.Node*): dom.Element =
    children.foreach(parent.appendChild)
    parent

  def button(css: String, key: String, onPress: () => Unit): dom.Element =
    val node = el("button", css)
    node.setAttribute("type", "button")
    node.setAttribute(KeyAttribute, key)
    node.addEventListener("click", (_: dom.Event) => onPress())
    node

  /** Swaps the children and puts focus back on the control that had it, if it is still there. */
  def replace(container: dom.Element, children: dom.Node*): Unit =
    val focused = Option(dom.document.activeElement).flatMap(node => Option(node.getAttribute(KeyAttribute)))
    container.replaceChildren(children*)
    focused.foreach { key =>
      Option(container.querySelector(s"""[$KeyAttribute="${cssEscape(key)}"]""")).foreach {
        case node: dom.HTMLElement => node.focus()
        case _                     => ()
      }
    }

  private def cssEscape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

/** SVG builders. Shapes are decoration unless a caller gives them a role. */
private[panel] object Svg:
  private val Namespace: String = "http://www.w3.org/2000/svg"

  def el(tag: String, attributes: (String, String)*): dom.Element =
    val node = dom.document.createElementNS(Namespace, tag)
    attributes.foreach((name, value) => node.setAttribute(name, value))
    node

  /** A stroke icon on a 24 unit grid, hidden from screen readers. */
  def icon(css: String, paths: String*): dom.Element =
    val root = el(
      "svg",
      "class" -> css,
      "viewBox" -> "0 0 24 24",
      "fill" -> "none",
      "stroke" -> "currentColor",
      "stroke-width" -> "1.8",
      "stroke-linecap" -> "round",
      "stroke-linejoin" -> "round",
      "aria-hidden" -> "true",
    )
    paths.foreach(d => root.appendChild(el("path", "d" -> d)))
    root

private[panel] object Icons:
  val Thermometer: Seq[String] = Seq("M14 14.8V5a2 2 0 1 0-4 0v9.8a4 4 0 1 0 4 0Z", "M12 9v7")
  val Droplet: Seq[String] = Seq("M12 3.5 6.8 10a6.2 6.2 0 1 0 10.4 0L12 3.5Z")
  val Battery: Seq[String] = Seq("M3.5 8h15v8h-15Z", "M21 11v2")
  val Close: Seq[String] = Seq("M6 6l12 12", "M18 6 6 18")
  val Screen: Seq[String] = Seq("M3 5h18v11H3Z", "M8 20h8", "M12 16v4")
