package com.worxbend.chillmate.platform.panel

/** The status sentences of one section. failed has no final period: the view adds the HTTP status and the period. */
private[panel] final case class SectionText(loading: String, empty: String, failed: String)
