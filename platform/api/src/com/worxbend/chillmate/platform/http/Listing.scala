package com.worxbend.chillmate.platform.http

/** A paged list: its JSON name, and a fingerprint of its filters that a page token must match. */
final case class Listing(name: String, fingerprint: String)
