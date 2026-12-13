package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.DeleteResult
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubInsertError
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.MetricsUrl
import com.worxbend.chillmate.platform.store.ReadingStore

import java.time.Clock
import wvlet.uni.http.Request
import wvlet.uni.http.Response

/** Endpoint handlers for hub CRUD operations under /v1/hubs. */
private[http] final class HubHandlers(
    store: ReadingStore,
    clock: Clock,
    paging: Paging,
    idempotency: Idempotency,
):
  def listHubs(request: Request, requestId: String): Response =
    val listed = for
      query <- QueryParams.read(request, Paging.Params, requestId)
      page <- Paging.pageRequest(query, requestId)
      after <- paging.resolveKey(page.token, Paging.hubs, requestId)(Paging.hubKey)
    yield
      val rows = store.listHubs(after, page.size + 1)
      paging.issuePageResponse(rows, page.size, Paging.hubs)(_.id.value, WireJson.hub)
    listed.merge

  def createHub(request: Request, requestId: String): Response =
    idempotency.withKeyOutcome(request, requestId) { (key, buffered) =>
      val created = for
        query <- QueryParams.read(buffered, Set(WireParams.HubId), requestId)
        id <- RequestArguments.hubId(query.get(WireParams.HubId), requestId)
        fields <- JsonBodyReader.jsonObject(buffered, requestId)
        _ <- JsonBodyReader.rejectUnknown(fields, Set(WireParams.MetricsUrl), requestId)
        url <- RequestArguments.requiredMetricsUrl(fields, requestId)
        saved <- insertHub(id, url, key, requestId)
      yield createdHub(saved)
      created match
        case Right(response) => KeyOutcome.Persisted(response)
        case Left(problem)   => KeyOutcome.Cache(problem)
    }

  def getHub(id: HubId, request: Request, requestId: String): Response =
    val found = for
      _ <- QueryParams.read(request, Set.empty, requestId)
      hub <- store.findHub(id).toRight(Problems.notFound(requestId))
    yield Response.ok.withJsonContent(WireJson.hub(hub))
    found.merge

  def patchHub(id: HubId, request: Request, requestId: String): Response =
    val patched = for
      query <- QueryParams.read(request, Set(WireParams.UpdateMask), requestId)
      fields <- JsonBodyReader.jsonObject(request, requestId)
      _ <- JsonBodyReader.rejectUnknown(fields, Set(WireParams.MetricsUrl), requestId)
      url <- RequestArguments.maskedMetricsUrl(query.get(WireParams.UpdateMask), fields, requestId)
      hub <- applyPatch(id, url).toRight(Problems.notFound(requestId))
    yield Response.ok.withJsonContent(WireJson.hub(hub))
    patched.merge

  def deleteHub(id: HubId, request: Request, requestId: String): Response =
    val deleted = for
      query <- QueryParams.read(request, Set(WireParams.Force), requestId)
      policy <- RequestArguments.deletePolicy(query.get(WireParams.Force), requestId)
    yield deleteResponse(store.deleteHub(id, policy), requestId)
    deleted.merge

  /** The key is completed in the same transaction as the insert. */
  private def insertHub(id: HubId, url: MetricsUrl, key: Option[String], requestId: String): Either[Response, HubRecord] =
    val now = clock.instant()
    val writer = key.map(value => (saved: HubRecord) => Idempotency.snapshot(value, createdHub(saved)))
    store.insertHub(HubRecord(id, url.value, now, now), writer).left.map { case HubInsertError.AlreadyExists =>
      Problems.alreadyExists(requestId)
    }

  private def applyPatch(id: HubId, url: Option[MetricsUrl]): Option[HubRecord] =
    url match
      case None          => store.findHub(id)
      case Some(nextUrl) => store.updateMetricsUrl(id, nextUrl.value, clock.instant())

  private def deleteResponse(outcome: DeleteResult, requestId: String): Response =
    outcome match
      case DeleteResult.Missing => Problems.notFound(requestId)
      case DeleteResult.Blocked => Problems.failedPrecondition(requestId)
      case DeleteResult.Deleted => Response.noContent

  private def createdHub(hub: HubRecord): Response =
    Response.created.withJsonContent(WireJson.hub(hub)).withLocation(s"/v1/hubs/${hub.id.value}")
