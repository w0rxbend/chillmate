package com.worxbend.chillmate.platform.domain

/** Where a page ended: the list, the filter fingerprint, and the last sort key. */
final case class PageCursor(listName: String, fingerprint: String, sortKey: String)
