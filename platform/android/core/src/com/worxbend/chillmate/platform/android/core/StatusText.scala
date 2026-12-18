package com.worxbend.chillmate.platform.android.core

/** A headline and the sentences under it. */
final case class Message(title: String, detail: String)

/** The words for every failure, with what to do about it. */
object StatusText:
  /** The full message, for a screen with nothing else to show. */
  def failure(failure: LoadFailure, base: BaseUrl): Message =
    failure match
      case LoadFailure.Offline =>
        Message("You are offline", "Join the Wi-Fi network your computer is on. The app tries again every minute.")
      case LoadFailure.NeedsLocalNetwork =>
        Message(
          "Allow local network access",
          s"Android asks before an app talks to devices on your network. Allow it so the app can read ${base.host}.",
        )
      case LoadFailure.Unreachable =>
        Message("Cannot reach the server", s"Nothing answered at ${base.value}. ${check(base)}")
      case LoadFailure.TimedOut =>
        Message("The server did not answer in time", s"${base.value} took too long. ${check(base)}")
      case LoadFailure.HostRejected =>
        Message(
          "The API refused this address",
          "The API answers only requests addressed to 127.0.0.1. Use the dashboard's port: its /v1 proxy " +
            s"forwards to the API for you. $PanelPortWords ${reverse(portOf(base))}",
        )
      case LoadFailure.NameRejected =>
        val instead =
          if base.isLoopback then s"Use http://127.0.0.1:${portOf(base)}."
          else s"Use the computer's numeric LAN IP, as in http://192.168.1.20:${portOf(base)}."
        Message(
          "The dashboard refused this name",
          s"Its server answers to IP addresses and localhost, not to \"${base.host}\". $instead",
        )
      case LoadFailure.Http(status, None) if status >= ServerError =>
        Message(
          "The API behind the dashboard did not answer",
          s"${base.value} answered HTTP $status with no API error, as the dashboard's proxy does when the API " +
            "is down or restarting. Check that the api container is running: docker compose ps in platform/. " +
            "The app tries again every minute.",
        )
      case LoadFailure.Http(status, detail) =>
        Message(
          s"The server answered HTTP $status",
          detail.getOrElse(s"Check that ${base.value} is the chillmate dashboard or API."),
        )
      case LoadFailure.BadDocument =>
        Message(
          "That is not chillmate data",
          s"${base.value} answered, but not with the API's JSON. Use the dashboard's address and port. $PanelPortWords",
        )
      case LoadFailure.TooLarge => Message("The reply was too large", "The server sent more than the app reads.")
      case LoadFailure.BadAddress =>
        Message("The server address is not valid", "Open Settings and enter one like http://192.168.1.20:5175.")
      case LoadFailure.Cancelled =>
        Message("The load was stopped", "A newer request replaced it. Tap refresh to load again.")

  /** A few words, for a banner over rows that are still shown. */
  def short(failure: LoadFailure): String =
    failure match
      case LoadFailure.Offline           => "you are offline"
      case LoadFailure.NeedsLocalNetwork => "local network access is not allowed"
      case LoadFailure.Unreachable       => "the server did not answer"
      case LoadFailure.TimedOut          => "the server timed out"
      case LoadFailure.HostRejected      => "the API refused this address"
      case LoadFailure.NameRejected      => "the dashboard refused this name"
      case LoadFailure.BadDocument       => "the reply was not chillmate data"
      case LoadFailure.TooLarge          => "the reply was too large"
      case LoadFailure.BadAddress        => "the server address is not valid"
      case LoadFailure.Cancelled         => "the load was stopped"
      case LoadFailure.Http(status, None) if status >= ServerError =>
        s"the API did not answer (HTTP $status)"
      case LoadFailure.Http(status, _) => s"HTTP $status"

  /** The settings screen's connection test: hubs as the API lists them, and their sensors. */
  def reached(directory: Directory): String =
    s"Reached the API: ${count(directory.hubs, "hub")}, ${count(directory.rooms.length, "sensor")}."

  private def count(n: Int, noun: String): String = s"$n ${if n == 1 then noun else s"${noun}s"}"

  /** A 5xx without a problem document came from the dashboard's proxy, not from the API. */
  private val ServerError: Int = 500

  /** The compose default for CHILLMATE_PANEL_PORT. BaseUrl.Default uses 5175, a port set in platform/.env. */
  val PanelPort: Int = 5173

  private val PanelPortWords: String =
    s"The dashboard's port is CHILLMATE_PANEL_PORT in platform/.env, $PanelPort if it is not set."

  /** The typed port, or the compose default when the address has none. */
  private def portOf(base: BaseUrl): Int = base.port.getOrElse(PanelPort)

  /** The loopback route that works without changing the dashboard: adb forwards the same port. */
  private def reverse(port: Int): String =
    s"On the emulator or a phone on USB, run adb reverse tcp:$port tcp:$port on the computer " +
      s"and use http://127.0.0.1:$port."

  /** What to check when nothing answered: a missing port, a loopback address with no adb reverse
    * behind it, or else where the server should be.
    */
  def check(base: BaseUrl): String =
    base.port match
      case None =>
        s"The address has no port. $PanelPortWords For example http://${base.host}:$PanelPort."
      case Some(port) if base.isLoopback =>
        s"${base.host} is this phone itself. On the computer, run adb reverse tcp:$port tcp:$port " +
          "with the phone on USB or the emulator running, then try again."
      case Some(port) => where(port)

  /** Where the server should be, for an address that is neither loopback nor missing its port. */
  def where(port: Int): String =
    s"Start the stack with docker compose up -d in platform/. ${reverse(port)} " +
      "On Wi-Fi, use the computer's numeric LAN IP, start the panel with CHILLMATE_PANEL_HOST=0.0.0.0, " +
      s"and open port $port in the firewall."
