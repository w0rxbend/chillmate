package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** The content of one section for one paint. body follows the status line. */
private[panel] final case class SectionView(phase: Phase, notice: Notice, body: Vector[dom.Element])
