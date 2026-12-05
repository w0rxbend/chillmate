package com.worxbend.chillmate.platform.panel

/** Holds the one state value of a page.
  * Exception to the no-var rule: browser callbacks run one at a time on the event loop, and each
  * one replaces the whole value. Revisit if a worker shares this store.
  */
private[panel] final class Store[A](initial: A):
  private var current: A = initial

  def state: A = current

  def update(step: A => A): Unit = current = step(current)
