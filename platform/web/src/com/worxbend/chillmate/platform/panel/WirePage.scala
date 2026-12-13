package com.worxbend.chillmate.platform.panel

import wvlet.uni.json.JSON.JSONArray
import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.json.JSON.JSONValue

/** The list envelope every page document shares. Field names follow openapi.yaml. */
private[panel] trait WirePage[+A]:
  def rowsOnPage: Vector[A]

  def next_page_token: Option[String]

  /** Required JSON array property name on the top-level page object, if wire-decoded. */
  def rowsField: Option[String] = None

  /** True when decoded collections and required row fields are non-null. */
  def isValidWire: Boolean = true

private[panel] object WirePage:
  def isValidDocument(page: WirePage[?], parsed: JSONValue): Boolean =
    hasExpectedRowsField(parsed, page.rowsField) && hasValidToken(page.next_page_token) && page.isValidWire

  def nonNullStrings(fields: String*): Boolean =
    fields.forall(_ != null)

  def validRows[A](rows: Seq[A])(isValidRow: A => Boolean): Boolean =
    rows != null && rows.forall(row => row != null && isValidRow(row))

  private def hasValidToken(token: Option[String]): Boolean =
    token != null && token.forall(_ != null)

  private def hasExpectedRowsField(parsed: JSONValue, rowsField: Option[String]): Boolean =
    rowsField.forall(field => hasJsonArray(parsed, field))

  private def hasJsonArray(parsed: JSONValue, field: String): Boolean =
    parsed match
      case envelope: JSONObject =>
        envelope.get(field) match
          case Some(_: JSONArray) => true
          case _                  => false
      case _ => false
