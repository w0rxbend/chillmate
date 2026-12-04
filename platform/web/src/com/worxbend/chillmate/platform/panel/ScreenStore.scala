package com.worxbend.chillmate.platform.panel

/** Holds the one screen of this page.
  * Exception to the no-var rule: browser callbacks run one at a time on the event loop, and each
  * one replaces the whole value. Revisit if a second view or a worker shares this store.
  */
private[panel] final class ScreenStore(initial: Screen):
  private var current: Screen = initial

  def screen: Screen = current

  def update(step: Screen => Screen): Unit = current = step(current)
