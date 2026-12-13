package com.worxbend.chillmate.platform.panel

import PanelTestSupport.*
import org.scalajs.dom
import utest.*

object HtmlTest extends TestSuite:
  val tests: Tests = Tests {
    test("el sets class attribute only when css is non-empty") {
      withFakeDom() {
        val emptyCss = Html.el("tr", "").asInstanceOf[FakeNode]
        val withCss = Html.el("div", "card").asInstanceOf[FakeNode]
        assert(!emptyCss.attrs.contains("class"))
        assert(withCss.attrs.get("class") == Some("card"))
      }
    }

    test("add and append attach children in order") {
      withFakeDom() {
        val parent = Html.el("div", "wrap")
        val first = Html.el("span", "one")
        val second = Html.el("span", "two")
        Html.add(parent, first, second)
        val third = Html.el("span", "three")
        val returned = Html.append(parent, third)
        assert(returned eq parent)
        assert(
          parent.asInstanceOf[FakeNode].children.toVector.map(_.attrs.get("class")) ==
            Vector(Some("one"), Some("two"), Some("three"))
        )
      }
    }

    test("replace does not steal focus when activeElement is outside the container") {
      val outside = new FakeNode("button")
      outside.setAttribute(Html.KeyAttribute, "room:hall")
      val container = new FakeNode("div")
      val child = new FakeNode("button")
      child.setAttribute(Html.KeyAttribute, "room:hall")

      withFakeDom(active = outside) {
        Html.replace(container.asInstanceOf[dom.Element], child.asInstanceOf[dom.Node])
        assert(child.focusCalls == 0)
      }
    }

    test("replace restores focus with preventScroll for keys with special characters") {
      val trickyKey = """room:hubs/a"b\c[d]""" + "\ne"
      val oldButton = new FakeNode("button")
      oldButton.setAttribute(Html.KeyAttribute, trickyKey)
      val container = new FakeNode("div")
      container.replaceChildren(oldButton)

      val otherButton = new FakeNode("button")
      otherButton.setAttribute(Html.KeyAttribute, "room:other")
      val newButton = new FakeNode("button")
      newButton.setAttribute(Html.KeyAttribute, trickyKey)

      withFakeDom(active = oldButton) {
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
