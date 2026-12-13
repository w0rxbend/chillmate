package com.worxbend.chillmate.platform.panel

import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.weaver.Weaver

private[panel] final case class HubRow(
    name: String,
    metrics_url: String,
    create_time: String,
    update_time: String
) derives Weaver:
  def isValidWire: Boolean =
    WirePage.nonEmptyString(name) && WirePage.nonNullStrings(metrics_url, create_time, update_time)

private[panel] object HubRow:
  def isValidJson(raw: JSONObject): Boolean =
    WirePage.hasNonEmptyString(raw, "name") &&
      WirePage.hasStrings(raw, "metrics_url", "create_time", "update_time")

private[panel] final case class HubPage(hubs: Seq[HubRow], next_page_token: Option[String])
    extends WirePage[HubRow] derives Weaver:
  def rowsOnPage: Vector[HubRow] = hubs.toVector

  def rowsField: String = "hubs"

  def isValidWire: Boolean =
    WirePage.validRows(hubs)(_.isValidWire)

  def isValidRowJson(rawRow: JSONObject): Boolean =
    HubRow.isValidJson(rawRow)
