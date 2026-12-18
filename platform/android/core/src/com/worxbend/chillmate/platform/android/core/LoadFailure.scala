package com.worxbend.chillmate.platform.android.core

/** Why a load gave no rows. StatusText holds the words for each. */
enum LoadFailure:
  /** The phone has no network at all. */
  case Offline

  /** Android 17+ blocks the LAN until the person allows local network access. */
  case NeedsLocalNetwork

  /** Nothing answered: refused, no route, or an unknown host. */
  case Unreachable

  /** The server took longer than HttpGet allows. */
  case TimedOut

  /** The API accepts only a loopback Host header and got another: the app reached the API's own port,
    * or a proxy without changeOrigin passed the phone's Host on.
    */
  case HostRejected

  /** The dashboard's dev server (Vite) answers only to IP addresses, localhost and its allowedHosts. */
  case NameRejected

  /** A status other than 200. detail is the problem document's detail, when it had one. */
  case Http(status: Int, detail: Option[String])

  /** The body was not JSON of the expected shape. */
  case BadDocument

  /** The body was larger than HttpGet reads. */
  case TooLarge

  /** The saved server address cannot be turned into a request. */
  case BadAddress

  /** The app stopped the load because a newer one replaced it. Feed drops this, so no screen shows it. */
  case Cancelled
