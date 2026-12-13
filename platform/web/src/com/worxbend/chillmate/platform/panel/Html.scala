package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** Small DOM builders. Text always goes in as textContent, never as markup. */
private[panel] object Html:
  /** Marks a control so focus can return to it after a repaint replaces it. */
  val KeyAttribute: String = "data-key"

  def el(tag: String, css: String): dom.Element =
    val node = dom.document.createElement(tag)
    if css.nonEmpty then node.setAttribute("class", css)
    node

  def text(tag: String, css: String, value: String): dom.Element =
    val node = el(tag, css)
    node.textContent = value
    node

  def span(css: String): dom.Element = el("span", css)

  def spanText(css: String, value: String): dom.Element = text("span", css, value)

  def textNode(value: String): dom.Text = dom.document.createTextNode(value)

  def add(parent: dom.Element, children: dom.Node*): Unit =
    children.foreach { child =>
      val _ = parent.appendChild(child)
    }

  def append(parent: dom.Element, children: dom.Node*): dom.Element =
    add(parent, children*)
    parent

  def button(css: String, key: String, onPress: () => Unit): dom.Element =
    val node = el("button", css)
    node.setAttribute("type", "button")
    node.setAttribute(KeyAttribute, key)
    node.addEventListener("click", (_: dom.Event) => onPress())
    node

  /** Swaps the children and puts focus back on the control that had it, if it is still there. */
  def replace(container: dom.Element, children: dom.Node*): Unit =
    val focused = Option(dom.document.activeElement)
      .filter(container.contains)
      .flatMap(node => Option(node.getAttribute(KeyAttribute)))
    container.replaceChildren(children*)
    focused.foreach { key =>
      findByKey(container, key).foreach {
        case node: dom.HTMLElement => node.focus(new dom.FocusOptions { preventScroll = true })
        case _                     => ()
      }
    }

  private def findByKey(container: dom.Element, key: String): Option[dom.Element] =
    val candidates = container.querySelectorAll(s"[$KeyAttribute]")
    (0 until candidates.length).iterator
      .map(candidates.item)
      .collectFirst { case element: dom.Element if element.getAttribute(KeyAttribute) == key => element }

/** Styling parameters shared by sparkline and full chart SVG series. */
private[panel] final case class SeriesStyle(prefix: String, width: Double, height: Double, pointRadius: String)

/** SVG builders. Shapes are decoration unless a caller gives them a role. */
private[panel] object Svg:
  private val Namespace: String = "http://www.w3.org/2000/svg"

  def el(tag: String, attributes: (String, String)*): dom.Element =
    val node = dom.document.createElementNS(Namespace, tag)
    attributes.foreach((name, value) => node.setAttribute(name, value))
    node

  /** Appends the filled area, stroke line, and isolated single-point circle markers to an SVG root. */
  def appendSeries(root: dom.Element, points: Vector[Point], domain: PlotDomain, style: SeriesStyle): Unit =
    val computed = Plot.paths(points, domain, style.width, style.height)
    Html.add(
      root,
      el("path", "class" -> s"${style.prefix}-area", "d" -> computed.area),
      el("path", "class" -> s"${style.prefix}-line", "d" -> computed.line, "vector-effect" -> "non-scaling-stroke"),
    )
    computed.singles.foreach { point =>
      Html.add(
        root,
        el(
          "circle",
          "class" -> s"${style.prefix}-point",
          "cx" -> Plot.round(domain.x(point.atMillis, style.width)),
          "cy" -> Plot.round(domain.y(point.value, style.height)),
          "r" -> style.pointRadius,
          "fill" -> "var(--accent)",
        ),
      )
    }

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
    paths.foreach(d => Html.add(root, el("path", "d" -> d)))
    root

private[panel] object Icons:
  val Thermometer: Seq[String] = Seq("M14 14.8V5a2 2 0 1 0-4 0v9.8a4 4 0 1 0 4 0Z", "M12 9v7")
  val Battery: Seq[String] = Seq("M3.5 8h15v8h-15Z", "M21 11v2")
  val Close: Seq[String] = Seq("M6 6l12 12", "M18 6 6 18")
