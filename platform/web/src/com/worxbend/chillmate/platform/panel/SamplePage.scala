package com.worxbend.chillmate.platform.panel

import wvlet.uni.weaver.Weaver

private[panel] final case class SampleRow(
    name: String,
    metric: String,
    value: Double,
    observed_at: String,
    scrape: String
) derives Weaver

private[panel] final case class SamplePage(samples: Seq[SampleRow], next_page_token: Option[String])
    extends WirePage[SampleRow] derives Weaver:
  def rowsOnPage: Vector[SampleRow] = samples.toVector
