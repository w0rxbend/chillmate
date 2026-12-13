package com.worxbend.chillmate.platform.http

import wvlet.uni.http.ContentType
import wvlet.uni.http.Request
import wvlet.uni.http.Response

/** Single-value Content-Type extraction with multiplicity checks and contentType fallback. */
private[http] object ContentTypes:
  val Header: String = "Content-Type"

  def of(request: Request): Option[String] =
    extract(request.headerValues(Header), request.contentType)

  def of(response: Response): Option[String] =
    extract(response.headerValues(Header), response.contentType)

  private def extract(headers: Seq[String], fallback: Option[ContentType]): Option[String] =
    headers match
      case Seq()       => fallback.map(ContentType.value)
      case Seq(single) => Some(single)
      case _           => None
