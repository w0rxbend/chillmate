package com.worxbend.chillmate.platform.dash

/** The rows of one list page. hasMore is true when the platform returned a next page token. */
final case class Page[+A](rows: Vector[A], hasMore: Boolean)
