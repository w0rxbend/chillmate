package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.IdSource
import com.worxbend.chillmate.platform.domain.PageCursor
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleKey
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.SampleRecord
import com.worxbend.chillmate.platform.domain.ScrapeKey
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.IdPattern
import com.worxbend.chillmate.platform.store.ReadingStore

import java.time.Clock
import wvlet.uni.http.Response
import wvlet.uni.json.JSON.JSONValue

/** Page tokens: each one names a stored cursor, and a cursor is good only for the list that issued it. */
final class Paging(store: ReadingStore, ids: IdSource, clock: Clock):
  /** The last sort key of the previous page, or None for the first page. */
  def resolveCursor(token: Option[String], listing: Listing, requestId: String): Either[Response, Option[String]] =
    token match
      case None                                          => Right(None)
      case Some(value) if !IdPattern.isPageToken(value) => Left(Problems.badPageToken(requestId))
      case Some(value) =>
        store.findCursor(value) match
          case None => Left(Problems.badPageToken(requestId))
          case Some(cursor) if cursor.listName != listing.name || cursor.fingerprint != listing.fingerprint =>
            val detail = "page_token does not match this list."
            Left(Problems.invalid(requestId, detail, Problems.field(detail, "page_token")))
          case Some(cursor) => Right(Some(cursor.sortKey))

  /** Rows holds one more row than the page when a next page exists. */
  def pageOf[A](rows: Vector[A], pageSize: Int, listing: Listing)(
      sortKey: A => String,
      encode: A => JSONValue,
  ): Response =
    val hasNext = rows.length > pageSize
    val kept = if hasNext then rows.take(pageSize) else rows
    val token =
      if hasNext && kept.nonEmpty then
        val issued = ids.pageToken()
        store.putCursor(issued, PageCursor(listing.name, listing.fingerprint, sortKey(kept.last)), clock.instant())
        Some(issued)
      else None
    Response.ok.withJsonContent(WireJson.list(listing.name, kept.map(encode), token))

object Paging:
  val DefaultPageSize: Int = 50
  val MaxPageSize: Int = 1000
  val Params: Set[String] = Set("page_size", "page_token")

  /** Separates the parts of a fingerprint or a sort key. */
  private val Separator = "\u001f"

  val hubs: Listing = Listing("hubs", "hubs")

  def sensors(hub: HubId): Listing = Listing("sensors", s"sensors$Separator${hub.value}")

  def scrapes(hub: HubId): Listing = Listing("scrapes", s"scrapes$Separator${hub.value}")

  def samples(query: SampleQuery): Listing =
    val window = query.window
    val parts = Vector(
      "samples",
      query.hubId.value,
      query.sensorId.value,
      window.metric.getOrElse(""),
      window.start.map(TimeText.write).getOrElse(""),
      window.end.map(TimeText.write).getOrElse(""),
    )
    Listing("samples", parts.mkString(Separator))

  def pageRequest(query: Map[String, String], requestId: String): Either[Response, PageRequest] =
    pageSize(query.get("page_size"), requestId).map(size => PageRequest(size, query.get("page_token")))

  def sampleSortKey(row: SampleRecord): String =
    Vector(TimeText.write(row.observedAt), row.metric, row.sampleId.value).mkString(Separator)

  def scrapeSortKey(row: ScrapeRecord): String =
    Vector(TimeText.write(row.startedAt), row.scrapeId.value).mkString(Separator)

  def sampleKey(raw: Option[String], requestId: String): Either[Response, Option[SampleKey]] =
    raw match
      case None => Right(None)
      case Some(value) =>
        val key = value.split(Separator, -1) match
          case Array(time, metric, id) => TimeText.read(time).map(SampleKey(_, metric, ResourceId.trusted(id)))
          case _                        => None
        key.map(Some(_)).toRight(Problems.badPageToken(requestId))

  def scrapeKey(raw: Option[String], requestId: String): Either[Response, Option[ScrapeKey]] =
    raw match
      case None => Right(None)
      case Some(value) =>
        val key = value.split(Separator, -1) match
          case Array(time, id) => TimeText.read(time).map(ScrapeKey(_, ResourceId.trusted(id)))
          case _               => None
        key.map(Some(_)).toRight(Problems.badPageToken(requestId))

  /** Zero means the default. A size above the limit, even one too large for an Int, means the limit. */
  private def pageSize(raw: Option[String], requestId: String): Either[Response, Int] =
    raw match
      case None => Right(DefaultPageSize)
      case Some(text) if text.forall(_.isDigit) && text.nonEmpty =>
        val parsed =
          try text.toInt
          catch case _: NumberFormatException => MaxPageSize
        Right(if parsed == 0 then DefaultPageSize else math.min(parsed, MaxPageSize))
      case Some(_) =>
        Left(Problems.invalid(requestId, Problems.PageSizeDetail, Problems.field(Problems.PageSizeDetail, "page_size")))
