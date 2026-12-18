package com.worxbend.chillmate.platform.android

import android.app.Activity
import android.app.Application
import com.worxbend.chillmate.platform.android.core.HttpGet

/** One feed and one settings store per process, so a rotated screen finds its data still there. */
final class ChillmateApp extends Application:
  lazy val settings: Settings = Settings(this)
  lazy val feed: Feed = Feed(settings, Access.preflight(this), HttpGet.Default.fetch)

object ChillmateApp:
  def of(activity: Activity): ChillmateApp =
    activity.getApplication match
      case app: ChillmateApp => app
      case other             => throw IllegalStateException(s"Unexpected application class ${other.getClass.getName}")
