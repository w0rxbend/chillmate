package com.worxbend.chillmate.platform.android

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as SystemSettings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.worxbend.chillmate.platform.android.core.*
import java.time.ZoneId

/** The rooms screen: one card per sensor across every hub, refreshed every minute while shown.
  * Exception to the no-var rule: the fields hold this screen's views and what they last showed,
  * touched on the main thread only.
  */
final class RoomsActivity extends Activity, Feed.Watcher:
  private lazy val feed: Feed = ChillmateApp.of(this).feed
  private var views: Option[RoomsViews] = None
  private var cards: Vector[(RoomId, RoomCardView)] = Vector.empty
  private var columns: Int = 1
  private var askedForLocalNetwork: Boolean = false
  /** Android said no and will not show its dialog again, so only app settings can grant it. */
  private var localNetworkBlocked: Boolean = false
  /** The notice's buttons as last built, so a redraw keeps them, with any press or focus on them. */
  private var noticeButtons: Vector[(Action, String)] = Vector.empty

  /** The views render updates. */
  private final case class RoomsViews(
      summary: TextView,
      progress: ProgressBar,
      banner: TextView,
      notice: LinearLayout,
      noticeTitle: TextView,
      noticeDetail: TextView,
      noticeActions: LinearLayout,
      scroll: ScrollView,
      grid: LinearLayout,
  )

  override def onCreate(savedInstanceState: Bundle): Unit =
    super.onCreate(savedInstanceState)
    val saved = Option(savedInstanceState)
    askedForLocalNetwork = saved.exists(_.getBoolean(RoomsActivity.AskedKey, false))
    localNetworkBlocked = saved.exists(_.getBoolean(RoomsActivity.BlockedKey, false))
    columns = if getResources.getConfiguration.screenWidthDp >= RoomsActivity.TwoColumnDp then 2 else 1
    setContentView(build())

  override def onSaveInstanceState(outState: Bundle): Unit =
    super.onSaveInstanceState(outState)
    outState.putBoolean(RoomsActivity.AskedKey, askedForLocalNetwork)
    outState.putBoolean(RoomsActivity.BlockedKey, localNetworkBlocked)

  override def onStart(): Unit =
    super.onStart()
    if checkSelfPermission(Access.LocalNetwork) == PackageManager.PERMISSION_GRANTED then localNetworkBlocked = false
    feed.watch(this)
    render()

  override def onStop(): Unit =
    feed.unwatch(this)
    super.onStop()

  def feedChanged(): Unit = render()

  /** A grant reloads. A refusal stays on the notice; an empty result means the dialog was dismissed. */
  override def onRequestPermissionsResult(code: Int, permissions: Array[String], results: Array[Int]): Unit =
    super.onRequestPermissionsResult(code, permissions, results)
    if code == RoomsActivity.LocalNetworkRequest then
      if results.headOption.contains(PackageManager.PERMISSION_GRANTED) then
        localNetworkBlocked = false
        feed.refresh()
      else
        localNetworkBlocked = results.nonEmpty && !shouldShowRequestPermissionRationale(Access.LocalNetwork)
        render()

  private def build(): View =
    val root = Ui.column(this)
    Ui.fitSystemBars(root, Ui.px(this, 16f))

    val header = Ui.row(this)
    val words = Ui.column(this)
    val title = Ui.text(this, 26f, Palette.Ink, Ui.Bold)
    title.setText("Chillmate")
    Ui.heading(title)
    val summary = Ui.text(this, 13f, Palette.Muted, Ui.Medium)
    words.addView(title)
    words.addView(summary)
    header.addView(words, Ui.weighted(1f))
    header.addView(IconView(this, Icon.Refresh, "Refresh")(() => feed.refresh()))
    header.addView(IconView(this, Icon.Settings, "Settings")(() => openSettings()))
    root.addView(header, Ui.wide())

    val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
    progress.setIndeterminate(true)
    progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Palette.accent(0)))
    root.addView(progress, Ui.wide(Ui.px(this, 6f)))

    val banner = Ui.text(this, 14f, Palette.Ink, Ui.Medium)
    Ui.announced(banner)
    banner.setBackground(Ui.rounded(Palette.withAlpha(Palette.Late, 40), Ui.dp(this, 14f)))
    banner.setPadding(Ui.px(this, 14f), Ui.px(this, 10f), Ui.px(this, 14f), Ui.px(this, 10f))
    val bannerParams = Ui.wide()
    bannerParams.bottomMargin = Ui.px(this, 10f)
    root.addView(banner, bannerParams)

    val content = FrameLayout(this)
    val scroll = ScrollView(this)
    scroll.setClipToPadding(false)
    val grid = Ui.column(this)
    scroll.addView(grid)
    content.addView(scroll)

    val notice = Ui.column(this)
    notice.setGravity(Gravity.CENTER_VERTICAL)
    notice.setPadding(Ui.px(this, 8f), 0, Ui.px(this, 8f), Ui.px(this, 48f))
    val noticeTitle = Ui.text(this, 22f, Palette.Ink, Ui.Bold)
    Ui.heading(noticeTitle)
    val noticeDetail = Ui.text(this, 15f, Palette.Muted)
    noticeDetail.setLineSpacing(0f, 1.2f)
    val noticeActions = Ui.row(this)
    // The title and detail are read out together when they change; the buttons are not.
    val noticeWords = Ui.column(this)
    Ui.announced(noticeWords)
    noticeWords.addView(noticeTitle, Ui.wide())
    val detailParams = Ui.wide()
    detailParams.topMargin = Ui.px(this, 10f)
    detailParams.bottomMargin = Ui.px(this, 20f)
    noticeWords.addView(noticeDetail, detailParams)
    notice.addView(noticeWords, Ui.wide())
    notice.addView(noticeActions, Ui.wide())
    content.addView(notice)

    root.addView(content, Ui.rest())
    views = Some(RoomsViews(summary, progress, banner, notice, noticeTitle, noticeDetail, noticeActions, scroll, grid))
    root

  private def render(): Unit =
    views.foreach { v =>
      val state = feed.state
      val now = System.currentTimeMillis()
      val screen = RoomsScreen.of(state, feed.baseUrl, ZoneId.systemDefault())
      Ui.say(
        v.summary,
        if state.rooms.isEmpty then feed.baseUrl.value else HomeSummary.line(HomeSummary.of(state.rooms, now)),
      )
      v.progress.setVisibility(if state.refreshing then View.VISIBLE else View.INVISIBLE)
      screen match
        case RoomsScreen.Loading(detail) =>
          showNotice(v, Message("Loading", detail), Vector.empty)
        case RoomsScreen.Notice(message, actions) =>
          showNotice(v, message, actions)
          if actions.contains(Action.AllowLocalNetwork) && !askedForLocalNetwork then askForLocalNetwork()
        case RoomsScreen.Cards(banner) =>
          Ui.gone(v.notice, hidden = true)
          Ui.gone(v.scroll, hidden = false)
          Ui.gone(v.banner, banner.isEmpty)
          banner.foreach(Ui.say(v.banner, _))
          showCards(v, state, now)
    }

  private def showNotice(v: RoomsViews, message: Message, actions: Vector[Action]): Unit =
    Ui.gone(v.scroll, hidden = true)
    Ui.gone(v.banner, hidden = true)
    Ui.gone(v.notice, hidden = false)
    Ui.say(v.noticeTitle, message.title)
    Ui.say(v.noticeDetail, message.detail)
    val buttons = actions.map(action => action -> label(action))
    if buttons != noticeButtons then
      noticeButtons = buttons
      v.noticeActions.removeAllViews()
      buttons.zipWithIndex.foreach { case ((action, words), index) =>
        val button = Ui.pill(this, words, primary = index == 0)(() => perform(action))
        v.noticeActions.addView(button, Ui.wrap(Ui.px(this, 10f)))
      }

  /** Rebuilds the grid only when the rooms or their order change; otherwise each card just redraws. */
  private def showCards(v: RoomsViews, state: FeedState, now: Long): Unit =
    val ids = state.rooms.map(_.id)
    if cards.map(_._1) != ids then
      v.grid.removeAllViews()
      cards = state.rooms.map(room => room.id -> RoomCardView(this)(picked => openRoom(picked)))
      cards.grouped(columns).foreach { line =>
        val row = Ui.row(this)
        row.setGravity(Gravity.TOP)
        line.foreach { (_, card) =>
          val params = Ui.weighted(1f)
          params.setMargins(Ui.px(this, 4f), Ui.px(this, 6f), Ui.px(this, 4f), Ui.px(this, 6f))
          row.addView(card, params)
        }
        (line.length until columns).foreach(_ => row.addView(View(this), Ui.weighted(1f)))
        v.grid.addView(row, Ui.wide())
      }
    state.rooms.zip(cards).foreach { (room, entry) =>
      entry._2.show(CardData(room, state.accent(room.id), state.trends.getOrElse(room.id, Vector.empty), now))
    }

  private def label(action: Action): String =
    action match
      case Action.Retry             => "Try again"
      case Action.Settings          => "Server settings"
      case Action.AllowLocalNetwork => if localNetworkBlocked then "Open app settings" else "Allow access"

  private def perform(action: Action): Unit =
    action match
      case Action.Retry             => feed.refresh()
      case Action.Settings          => openSettings()
      case Action.AllowLocalNetwork => if localNetworkBlocked then openAppSettings() else askForLocalNetwork()

  private def askForLocalNetwork(): Unit =
    askedForLocalNetwork = true
    requestPermissions(Array(Access.LocalNetwork), RoomsActivity.LocalNetworkRequest)

  private def openAppSettings(): Unit =
    startActivity(
      Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName, null))
    )

  private def openSettings(): Unit = startActivity(Intent(this, classOf[SettingsActivity]))

  private def openRoom(room: Room): Unit =
    startActivity(DetailActivity.intent(this, room))

object RoomsActivity:
  private val AskedKey: String = "asked_local_network"
  private val BlockedKey: String = "local_network_blocked"
  private val LocalNetworkRequest: Int = 17
  private val TwoColumnDp: Int = 600
