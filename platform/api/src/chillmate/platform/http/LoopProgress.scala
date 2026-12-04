package chillmate.platform.http

/** In-process read of the scrape loop. Not an AIP-136 resource. */
trait LoopProgress:
  def current(): ProgressSnapshot
