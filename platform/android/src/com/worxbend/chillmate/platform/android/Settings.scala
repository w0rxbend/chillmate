package com.worxbend.chillmate.platform.android

import android.content.Context
import com.worxbend.chillmate.platform.android.core.BaseUrl

/** The server address, kept in shared preferences. A missing or unreadable value is the default. */
final class Settings(context: Context):
  private val prefs = context.getSharedPreferences(Settings.File, Context.MODE_PRIVATE)

  def baseUrl: BaseUrl =
    Option(prefs.getString(Settings.BaseUrlKey, null))
      .flatMap(BaseUrl.parse(_).toOption)
      .getOrElse(BaseUrl.Default)

  def save(url: BaseUrl): Unit = prefs.edit().putString(Settings.BaseUrlKey, url.value).apply()

object Settings:
  private val File: String = "chillmate"
  private val BaseUrlKey: String = "base_url"
