package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.scalajs.js
import utest.*

object HtmlTest extends TestSuite:
  private class FakeElement(val tag: String) extends js.Object:
    val attrs = js.Dictionary.empty[String]
    var children: js.Array[FakeElement] = js.Array()
    var focusedWith: js.UndefOr[js.Dynamic] = js.undefined
    var focusCalls: Int = 0

    def setAttribute(name: String, value: String): Unit =
      attrs(name) = value

    def getAttribute(name: String): String =
      attrs.getOrElse(name, null)

    def contains(other: js.Any): Boolean =
      (other.asInstanceOf[AnyRef] eq this) || children.exists(_.contains(other))

    def replaceChildren(next: FakeElement*): Unit =
      children = js.Array(next*)

    def appendChild(child: FakeElement): FakeElement =
      val _ = children.push(child)
      child

    def querySelectorAll(selector: String): js.Dynamic =
      val matched =
        if selector == s"[${Html.KeyAttribute}]" then children.filter(_.attrs.contains(Html.KeyAttribute))
        else js.Array[FakeElement]()
      js.Dynamic.literal(
        length = matched.length,
        item = (index: Int) => matched(index),
      )

    def focus(options: js.UndefOr[js.Dynamic] = js.undefined): Unit =
      focusCalls += 1
      focusedWith = options

  private def withFakeDom(active: FakeElement)(body: => Unit): Unit =
    val globalThis = js.Dynamic.global.globalThis
    val prevDoc = globalThis.document
    val prevElement = globalThis.Element
    val prevHtmlElement = globalThis.HTMLElement
    val fakeCtor = js.constructorOf[FakeElement]
    globalThis.Element = fakeCtor
    globalThis.HTMLElement = fakeCtor
    globalThis.document = js.Dynamic.literal(
      activeElement = active,
      createElement = (tag: String) => new FakeElement(tag),
    )
    try body
    finally
      globalThis.document = prevDoc
      globalThis.Element = prevElement
      globalThis.HTMLElement = prevHtmlElement

  val tests: Tests = Tests {
    test("el sets class attribute only when css is non-empty") {
      val dummy = new FakeElement("body")
      withFakeDom(dummy) {
        val emptyCss = Html.el("tr", "").asInstanceOf[FakeElement]
        val withCss = Html.el("div", "card").asInstanceOf[FakeElement]
        assert(!emptyCss.attrs.contains("class"))
        assert(withCss.attrs.get("class") == Some("card"))
      }
    }

    test("add and append attach children in order") {
      val dummy = new FakeElement("body")
      withFakeDom(dummy) {
        val parent = Html.el("div", "wrap")
        val first = Html.el("span", "one")
        val second = Html.el("span", "two")
        Html.add(parent, first, second)
        val third = Html.el("span", "three")
        val returned = Html.append(parent, third)
        assert(returned eq parent)
        assert(
          parent.asInstanceOf[FakeElement].children.toVector.map(_.attrs.get("class")) ==
            Vector(Some("one"), Some("two"), Some("three"))
        )
      }
    }

    test("replace does not steal focus when activeElement is outside the container") {
      val outside = new FakeElement("button")
      outside.setAttribute(Html.KeyAttribute, "room:hall")
      val container = new FakeElement("div")
      val child = new FakeElement("button")
      child.setAttribute(Html.KeyAttribute, "room:hall")

      withFakeDom(outside) {
        Html.replace(container.asInstanceOf[dom.Element], child.asInstanceOf[dom.Node])
        assert(child.focusCalls == 0)
      }
    }

    test("replace restores focus with preventScroll for keys with special characters") {
      val trickyKey = """room:hubs/a"b\c[d]""" + "\ne"
      val oldButton = new FakeElement("button")
      oldButton.setAttribute(Html.KeyAttribute, trickyKey)
      val container = new FakeElement("div")
      container.replaceChildren(oldButton)

      val otherButton = new FakeElement("button")
      otherButton.setAttribute(Html.KeyAttribute, "room:other")
      val newButton = new FakeElement("button")
      newButton.setAttribute(Html.KeyAttribute, trickyKey)

      withFakeDom(oldButton) {
        Html.replace(
          container.asInstanceOf[dom.Element],
          otherButton.asInstanceOf[dom.Node],
          newButton.asInstanceOf[dom.Node],
        )
        assert(otherButton.focusCalls == 0)
        assert(newButton.focusCalls == 1)
        assert(newButton.focusedWith.toOption.exists(_.preventScroll.asInstanceOf[Boolean]))
      }
    }
  }
