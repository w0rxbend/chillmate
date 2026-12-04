package chillmate.platform.http

import wvlet.uni.http.ContentType
import wvlet.uni.http.HttpMethod
import wvlet.uni.http.Response
import wvlet.uni.http.ServerSentEvent
import wvlet.uni.http.openapi.OpenAPI
import wvlet.uni.http.openapi.OpenAPIConfig
import wvlet.uni.http.router.Endpoint
import wvlet.uni.http.router.Router
import wvlet.uni.rx.Rx

/** Uni router surface. docs/openapi.yaml remains the AIP-136 contract. */
final class UniRouterSurface(completed: () => Int):
  @Endpoint(HttpMethod.GET, "/uni/router.yaml", "OpenAPI for this Uni router. Not the AIP-136 contract.")
  def routerYaml(): Response =
    val yaml = ContentType("application/yaml")
    Response.ok.withTextContent(UniRouterSurface.document).withContentType(yaml)

  @Endpoint(HttpMethod.GET, "/uni/scrape-passes", "One SSE event with the completed scrape-pass count.")
  def scrapePasses(): Response =
    Response.eventStream(Rx.single(passEvent(completed())))

  private def passEvent(completedPasses: Int): ServerSentEvent =
    ServerSentEvent
      .data(completedPasses.toString)
      .withEvent(UniPaths.PassEvent)
      .withId(completedPasses.toString)

object UniRouterSurface:
  val Title: String = "chillmate uni router"
  val Version: String = "v1"

  val router: Router = Router.of[UniRouterSurface]
  require(router.routes.exists(_.pathPattern == UniPaths.RouterYaml))
  require(router.routes.exists(_.pathPattern == UniPaths.ScrapePasses))

  val document: String =
    OpenAPI.of(router, OpenAPIConfig().withTitle(Title).withVersion(Version)).toYAML
