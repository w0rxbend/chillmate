package com.worxbend.chillmate.platform.android.core

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** The samples list as openapi.yaml describes it: interval_start inclusive, interval_end exclusive,
  * either one optional, observed_at ascending, and a page token bound to the filters it came with.
  * stamps are the stored sample times of one metric.
  */
final class SamplesServer(stamps: Vector[Long], metric: String, pageSize: Int):
  private val asked = Vector.newBuilder[String]

  def urls: Vector[String] = asked.result()

  val fetch: Fetch = url =>
    asked += url
    val query = SamplesServer.query(url)
    val start = query.get("interval_start").flatMap(Instants.millis)
    val end = query.get("interval_end").flatMap(Instants.millis)
    val filters = s"${query.get("interval_start")}|${query.get("interval_end")}|${query.get("metric")}"
    val offset = query.get("page_token") match
      case None => Some(0)
      case Some(token) =>
        token.split('~') match
          case Array(at, bound) if bound == filters.hashCode.toString => at.toIntOption
          case _                                                      => None
    offset match
      case None => Left(LoadFailure.Http(400, Some("page_token does not match this list.")))
      case Some(from) =>
        val inside = stamps.filter(at => start.forall(at >= _) && end.forall(at < _))
        val rows = if query.get("metric").forall(_ == metric) then inside else Vector.empty
        val page = rows.slice(from, from + pageSize).map { at =>
          s"""{"name":"n","metric":"$metric","value":20.5,"observed_at":"${Instants.stamp(at)}","scrape":"s"}"""
        }
        val next =
          if from + pageSize < rows.length then s""","next_page_token":"${from + pageSize}~${filters.hashCode}""""
          else ""
        Right(s"""{"samples":[${page.mkString(",")}]$next}""")

object SamplesServer:
  /** The decoded query of a URL. */
  def query(url: String): Map[String, String] =
    url.split('?').drop(1).headOption.toVector
      .flatMap(_.split('&'))
      .flatMap { pair =>
        pair.split("=", 2) match
          case Array(key, value) => Some(decode(key) -> decode(value))
          case _                 => None
      }
      .toMap

  private def decode(raw: String): String = URLDecoder.decode(raw, StandardCharsets.UTF_8)
