package com.worxbend.chillmate.platform.panel

import wvlet.uni.weaver.Weaver

private[panel] final case class SampleRow(
    name: String,
    metric: String,
    value: Double,
    observed_at: String,
    scrape: String
) derives Weaver:
  def isValidWire: Boolean =
    WirePage.nonNullStrings(name, metric, observed_at, scrape)

private[panel] final case class SamplePage(samples: Seq[SampleRow], next_page_token: Option[String])
    extends WirePage[SampleRow] derives Weaver:
  def rowsOnPage: Vector[SampleRow] = samples.toVector

  override def rowsField: Option[String] = Some("samples")

  override def isValidWire: Boolean =
    WirePage.validRows(samples)(_.isValidWire)
