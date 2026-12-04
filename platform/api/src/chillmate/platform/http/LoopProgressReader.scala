package chillmate.platform.http

final class LoopProgressReader(completed: () => Int) extends LoopProgress:
  def current(): ProgressSnapshot = ProgressSnapshot(completed())
