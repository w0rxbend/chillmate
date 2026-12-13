package com.worxbend.chillmate.platform.panel

import wvlet.uni.json.JSON.JSONArray
import wvlet.uni.json.JSON.JSONDouble
import wvlet.uni.json.JSON.JSONLong
import wvlet.uni.json.JSON.JSONNull
import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.json.JSON.JSONString
import wvlet.uni.json.JSON.JSONValue

/** The list envelope every page document shares. Field names follow openapi.yaml. */
private[panel] trait WirePage[+A]:
  def rowsOnPage: Vector[A]

  def next_page_token: Option[String]

  /** Required JSON array property name on the top-level page object. */
  def rowsField: String

  /** True when decoded collections and required row fields satisfy wire invariants. */
  def isValidWire: Boolean

  /** True when a raw JSON row object matches this page's row schema without Weaver coercion. */
  def isValidRowJson(rawRow: JSONObject): Boolean

private[panel] object WirePage:
  private val NextPageTokenField = "next_page_token"

  def isValidDocument(page: WirePage[?], parsed: JSONValue): Boolean =
    page != null && hasValidToken(page.next_page_token) && page.isValidWire && hasValidEnvelope(page, parsed)

  def nonEmptyString(value: String): Boolean =
    value != null && value.nonEmpty

  def nonNullStrings(fields: String*): Boolean =
    fields.forall(_ != null)

  def validRows[A](rows: Seq[A])(isValidRow: A => Boolean): Boolean =
    rows != null && rows.forall(row => row != null && isValidRow(row))

  def hasString(jsonObject: JSONObject, field: String): Boolean =
    hasRequiredField(jsonObject, field) {
      case JSONString(value) => value != null
      case _                 => false
    }

  def hasNonEmptyString(jsonObject: JSONObject, field: String): Boolean =
    hasRequiredField(jsonObject, field) {
      case JSONString(value) => nonEmptyString(value)
      case _                 => false
    }

  def hasStrings(jsonObject: JSONObject, fields: String*): Boolean =
    fields.forall(hasString(jsonObject, _))

  def hasFiniteNumber(jsonObject: JSONObject, field: String): Boolean =
    hasRequiredField(jsonObject, field) {
      case _: JSONLong       => true
      case JSONDouble(value) => value.isFinite
      case _                 => false
    }

  def hasValidObjectArray(jsonObject: JSONObject, field: String)(isValidElement: JSONObject => Boolean): Boolean =
    hasRequiredField(jsonObject, field) {
      case JSONArray(elements) => validObjectElements(elements, isValidElement)
      case _                   => false
    }

  private def hasValidEnvelope(page: WirePage[?], parsed: JSONValue): Boolean =
    parsed match
      case envelope: JSONObject if envelope.v != null =>
        hasValidRawToken(envelope) &&
        nonEmptyString(page.rowsField) &&
        hasValidPageRows(envelope, page)
      case _ => false

  private def hasValidPageRows(envelope: JSONObject, page: WirePage[?]): Boolean =
    val expectedLength = page.rowsOnPage.length
    hasRequiredField(envelope, page.rowsField) {
      case JSONArray(elements) =>
        elements != null && elements.length == expectedLength && validObjectElements(elements, page.isValidRowJson)
      case _ => false
    }

  private def validObjectElements(
      elements: IndexedSeq[JSONValue],
      isValidElement: JSONObject => Boolean,
  ): Boolean =
    elements != null && elements.forall {
      case element: JSONObject => element.v != null && isValidElement(element)
      case _                   => false
    }

  private def hasValidRawToken(envelope: JSONObject): Boolean =
    fieldValues(envelope, NextPageTokenField).forall {
      case JSONString(value) => value != null
      case _: JSONNull       => true
      case _                 => false
    }

  private def hasValidToken(token: Option[String]): Boolean =
    token != null && token.forall(_ != null)

  private def hasRequiredField(jsonObject: JSONObject, field: String)(isValid: JSONValue => Boolean): Boolean =
    val values = fieldValues(jsonObject, field)
    var found = false
    var allValid = true
    while allValid && values.hasNext do
      found = true
      allValid = isValid(values.next())
    found && allValid

  private def fieldValues(jsonObject: JSONObject, field: String): Iterator[JSONValue] =
    if jsonObject == null || jsonObject.v == null then Iterator.empty
    else jsonObject.v.iterator.collect { case (key, value) if key == field => value }
