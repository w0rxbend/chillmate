package com.worxbend.chillmate.platform.panel

import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.weaver.Weaver

private[panel] final case class SampleRow(
    name: String,
    metric: String,
    value: Double,
    observed_at: String,
    scrape: String
) derives Weaver:
  def isValidWire: Boolean =
    WirePage.nonNullStrings(name, metric, observed_at, scrape) && value.isFinite

private[panel] object SampleRow:
  def isValidJson(raw: JSONObject): Boolean =
    WirePage.hasStrings(raw, "name", "metric", "observed_at", "scrape") &&
      WirePage.hasFiniteNumber(raw, "value")

private[panel] final case class SamplePage(samples: Seq[SampleRow], next_page_token: Option[String])
    extends WirePage[SampleRow] derives Weaver:
  def rowsOnPage: Vector[SampleRow] = samples.toVector

  def rowsField: String = "samples"

  def isValidWire: Boolean =
    WirePage.validRows(samples)(_.isValidWire)

  def isValidRowJson(rawRow: JSONObject): Boolean =
    SampleRow.isValidJson(rawRow)
