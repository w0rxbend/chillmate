package com.worxbend.chillmate.platform.http

import java.util.Locale
import wvlet.uni.http.ContentType
import wvlet.uni.http.Request
import wvlet.uni.http.Response

/** Single-value Content-Type extraction with multiplicity checks and contentType fallback. */
private[platform] object ContentTypes:
  val Header: String = "Content-Type"

  def of(request: Request): Option[String] =
    extract(request.headerValues(Header), request.contentType)

  def of(response: Response): Option[String] =
    extract(response.headerValues(Header), response.contentType)

  /** Extracts the RFC 9110 media-type token before any ';', trimmed and lowercased with Locale.ROOT. */
  def mediaType(header: String): String =
    val semi = header.indexOf(';')
    val token = if semi < 0 then header else header.substring(0, semi)
    token.trim.toLowerCase(Locale.ROOT)

  private def extract(headers: Seq[String], fallback: Option[ContentType]): Option[String] =
    headers match
      case Seq()       => fallback.map(ContentType.value)
      case Seq(single) => Some(single)
      case _           => None
