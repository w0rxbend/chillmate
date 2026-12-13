package com.worxbend.chillmate.platform.panel

import wvlet.uni.weaver.Weaver

private[panel] final case class HubRow(
    name: String,
    metrics_url: String,
    create_time: String,
    update_time: String
) derives Weaver:
  def isValidWire: Boolean =
    WirePage.nonNullStrings(name, metrics_url, create_time, update_time)

private[panel] final case class HubPage(hubs: Seq[HubRow], next_page_token: Option[String])
    extends WirePage[HubRow] derives Weaver:
  def rowsOnPage: Vector[HubRow] = hubs.toVector

  override def rowsField: Option[String] = Some("hubs")

  override def isValidWire: Boolean =
    WirePage.validRows(hubs)(_.isValidWire)
