package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.IdPattern
import com.worxbend.chillmate.platform.domain.IdSource
import com.worxbend.chillmate.platform.domain.PageCursor
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleKey
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.SampleRecord
import com.worxbend.chillmate.platform.domain.ScrapeKey
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.store.CursorStore

import java.time.Clock
import wvlet.uni.http.Response
import wvlet.uni.json.JSON.JSONArray
import wvlet.uni.json.JSON.JSONNull
import wvlet.uni.json.JSON.JSONString
import wvlet.uni.json.JSON.JSONValue

/** Page tokens: each one names a stored cursor, and a cursor is good only for the list that issued it. */
final class Paging(store: CursorStore, ids: IdSource, clock: Clock):
  /** The last sort key of the previous page, or None for the first page. */
  def resolveCursor(token: Option[String], listing: Listing, requestId: String): Either[Response, Option[String]] =
    token match
      case None                                        => Right(None)
      case Some(value) if !IdPattern.isPageToken(value) => Left(Problems.badPageToken(requestId))
      case Some(value) =>
        store.findCursor(value) match
          case None => Left(Problems.badPageToken(requestId))
          case Some(cursor) if cursor.listName != listing.name || cursor.fingerprint != listing.fingerprint =>
            Left(Problems.invalidParameter(requestId, WireParams.PageToken, "page_token does not match this list."))
          case Some(cursor) => Right(Some(cursor.sortKey))

  /** Resolves a page token for `listing` and decodes the stored sort key into a typed cursor. */
  def resolveKey[A](token: Option[String], listing: Listing, requestId: String)(
      decode: (Option[String], String) => Either[Response, Option[A]]
  ): Either[Response, Option[A]] =
    resolveCursor(token, listing, requestId).flatMap(rawKey => decode(rawKey, requestId))

  /** Slices one page from `rows` (a lookahead row signals another page), persists the next cursor if needed,
    * and encodes the list response. Requires `pageSize > 0`.
    */
  def issuePageResponse[A](rows: Vector[A], pageSize: Int, listing: Listing)(
      sortKey: A => String,
      encode: A => JSONValue,
  ): Response =
    require(pageSize > 0, s"pageSize must be positive, got $pageSize.")
    val hasNext = rows.length > pageSize
    val kept = if hasNext then rows.take(pageSize) else rows
    val token =
      if hasNext then kept.lastOption.map(lastRow => persistNextCursor(listing, sortKey(lastRow)))
      else None
    Response.ok.withJsonContent(WireJson.list(listing.name, kept.map(encode), token))

  /** Backwards-compatible alias for [[issuePageResponse]]. */
  @deprecated("Use issuePageResponse instead.", "0.1.0")
  def pageOf[A](rows: Vector[A], pageSize: Int, listing: Listing)(
      sortKey: A => String,
      encode: A => JSONValue,
  ): Response =
    issuePageResponse(rows, pageSize, listing)(sortKey, encode)

  private def persistNextCursor(listing: Listing, sortKey: String): String =
    val token = ids.pageToken()
    store.putCursor(token, PageCursor(listing.name, listing.fingerprint, sortKey), clock.instant())
    token
end Paging

object Paging:
  val DefaultPageSize: Int = 50
  val MaxPageSize: Int = 1000
  val Params: Set[String] = Set(WireParams.PageSize, WireParams.PageToken)

  /** Separates the parts of a fingerprint or a sort key. */
  private val Separator = "\u001f"

  val hubs: Listing = Listing("hubs", "hubs")

  def sensors(hub: HubId): Listing = Listing("sensors", s"sensors$Separator${hub.value}")

  def scrapes(hub: HubId): Listing = Listing("scrapes", s"scrapes$Separator${hub.value}")

  def samples(query: SampleQuery): Listing =
    val window = query.window
    val fingerprint = JSONArray(
      IndexedSeq(
        JSONString("samples"),
        JSONString(query.hubId.value),
        JSONString(query.sensorId.value),
        optionalJsonString(window.metric),
        optionalJsonString(window.start.map(TimeText.write)),
        optionalJsonString(window.end.map(TimeText.write)),
      )
    ).toJSON
    Listing("samples", fingerprint)

  def pageRequest(query: Map[String, String], requestId: String): Either[Response, PageRequest] =
    pageSize(query.get(WireParams.PageSize), requestId).map(size => PageRequest(size, query.get(WireParams.PageToken)))

  def sampleSortKey(row: SampleRecord): String =
    s"${TimeText.write(row.observedAt)}$Separator${row.metric}$Separator${row.sampleId.value}"

  def scrapeSortKey(row: ScrapeRecord): String =
    s"${TimeText.write(row.startedAt)}$Separator${row.scrapeId.value}"

  def hubKey(raw: Option[String], requestId: String): Either[Response, Option[HubId]] =
    decodeKey(raw, requestId)(HubId.from)

  def sensorKey(raw: Option[String], requestId: String): Either[Response, Option[SensorId]] =
    decodeKey(raw, requestId)(SensorId.from)

  def sampleKey(raw: Option[String], requestId: String): Either[Response, Option[SampleKey]] =
    decodeSortKey(raw, requestId) {
      case Array(time, metric, id) =>
        for
          instant <- TimeText.read(time)
          resourceId <- ResourceId.from(id)
        yield SampleKey(instant, metric, resourceId)
      case _ => None
    }

  def scrapeKey(raw: Option[String], requestId: String): Either[Response, Option[ScrapeKey]] =
    decodeSortKey(raw, requestId) {
      case Array(time, id) =>
        for
          instant <- TimeText.read(time)
          resourceId <- ResourceId.from(id)
        yield ScrapeKey(instant, resourceId)
      case _ => None
    }

  private def decodeSortKey[A](raw: Option[String], requestId: String)(
      parse: Array[String] => Option[A]
  ): Either[Response, Option[A]] =
    decodeKey(raw, requestId)(encoded => parse(encoded.split(Separator, -1)))

  private def decodeKey[A](raw: Option[String], requestId: String)(
      parse: String => Option[A]
  ): Either[Response, Option[A]] =
    raw match
      case None          => Right(None)
      case Some(encoded) => parse(encoded).map(Some(_)).toRight(Problems.badPageToken(requestId))

  /** Zero means the default. A size above the limit, even one too large for an Int, means the limit. */
  private def pageSize(raw: Option[String], requestId: String): Either[Response, Int] =
    raw match
      case None => Right(DefaultPageSize)
      case Some(text) if text.nonEmpty && text.forall(isAsciiDigit) =>
        val parsed = text.toIntOption.getOrElse(MaxPageSize)
        Right(if parsed == 0 then DefaultPageSize else math.min(parsed, MaxPageSize))
      case Some(_) =>
        Left(Problems.invalidParameter(requestId, WireParams.PageSize, Problems.PageSizeDetail))

  private def optionalJsonString(value: Option[String]): JSONValue =
    value.fold[JSONValue](JSONNull())(JSONString(_))

  private def isAsciiDigit(char: Char): Boolean = char >= '0' && char <= '9'
