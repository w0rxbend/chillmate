package com.worxbend.chillmate.platform.panel

/** The list envelope every page document shares. Field names follow openapi.yaml. */
private[panel] trait WirePage[+A]:
  def rowsOnPage: Vector[A]

  def next_page_token: Option[String]
