package chillmate.platform.http

/** Paths outside /v1. The AIP-136 contract stays on the hand-rolled matcher. */
object UniPaths:
  val RouterYaml: String = "/uni/router.yaml"
  val ScrapePasses: String = "/uni/scrape-passes"
  val PassEvent: String = "scrape-pass"

  def requestPath(uriPath: String): String =
    val noQuery = cut(uriPath, '?')
    if noQuery.contains("://") then
      val rest = noQuery.drop(noQuery.indexOf("://") + 3)
      val slash = rest.indexOf('/')
      if slash < 0 then "/" else rest.substring(slash)
    else noQuery

  private def cut(text: String, mark: Char): String =
    val at = text.indexOf(mark)
    if at < 0 then text else text.substring(0, at)
