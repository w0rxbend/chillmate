package com.worxbend.chillmate.platform.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import com.worxbend.chillmate.platform.android.core.BaseUrl
import com.worxbend.chillmate.platform.android.core.LoadFailure

/** What Android must allow before a request can leave the phone. */
object Access:
  val LocalNetwork: String = Manifest.permission.ACCESS_LOCAL_NETWORK

  /** Android 17 drops LAN traffic from apps without this permission; loopback is exempt. */
  def needsLocalNetwork(context: Context, base: BaseUrl): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
      !base.isLoopback &&
      context.checkSelfPermission(LocalNetwork) != PackageManager.PERMISSION_GRANTED

  def isOnline(context: Context): Boolean =
    Option(context.getSystemService(classOf[ConnectivityManager])).exists(_.getActiveNetwork != null)

  /** The failure to show without sending anything, or None when the request may go. */
  def preflight(context: Context)(base: BaseUrl): Option[LoadFailure] =
    if base.isLoopback then None
    else if !isOnline(context) then Some(LoadFailure.Offline)
    else if needsLocalNetwork(context, base) then Some(LoadFailure.NeedsLocalNetwork)
    else None
