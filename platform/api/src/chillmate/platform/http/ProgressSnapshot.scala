package chillmate.platform.http

import wvlet.uni.weaver.Weaver

final case class ProgressSnapshot(completed: Int) derives Weaver
