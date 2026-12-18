package com.worxbend.chillmate.platform.android

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.worxbend.chillmate.platform.android.core.*

/** The server address, with a connection test and the words on where the server lives.
  * The test runs in the feed, so a rotated screen still shows it, and this screen only draws its state.
  * Exception to the no-var rule: result is this screen's view, set once on the main thread.
  */
final class SettingsActivity extends Activity, Feed.Watcher:
  private lazy val app: ChillmateApp = ChillmateApp.of(this)
  private var result: Option[TextView] = None

  override def onCreate(savedInstanceState: Bundle): Unit =
    super.onCreate(savedInstanceState)
    val fresh = Option(savedInstanceState).isEmpty
    if fresh then app.feed.forgetProbe()
    setContentView(build(fresh))

  override def onStart(): Unit =
    super.onStart()
    app.feed.watch(this)
    render()

  /** Leaving the screen stops its test; a rotation keeps it running. */
  override def onStop(): Unit =
    app.feed.unwatch(this)
    if isFinishing then app.feed.forgetProbe()
    super.onStop()

  def feedChanged(): Unit = render()

  /** This screen shows no rooms, so the feed does not refresh for it. */
  override def showsRooms: Boolean = false

  private def build(fresh: Boolean): View =
    val root = Ui.column(this)
    Ui.fitSystemBars(root, Ui.px(this, 16f))
    val header = Ui.row(this)
    header.addView(IconView(this, Icon.Back, "Back")(() => finish()))
    val title = Ui.text(this, 22f, Palette.Ink, Ui.Bold)
    title.setText("Server")
    Ui.heading(title)
    title.setPadding(Ui.px(this, 8f), 0, 0, 0)
    header.addView(title, Ui.weighted(1f))
    root.addView(header, Ui.wide())

    val scroll = ScrollView(this)
    val body = Ui.column(this)
    body.setPadding(0, Ui.px(this, 12f), 0, Ui.px(this, 24f))
    scroll.addView(body)
    root.addView(scroll, Ui.rest())

    val label = Ui.text(this, 13f, Palette.Muted, Ui.Medium)
    label.setText("Dashboard address")
    // TalkBack names the field by this label, not by its hint, which is an address too.
    label.setLabelFor(R.id.server_url)
    body.addView(label)
    val input = EditText(this)
    input.setId(R.id.server_url)
    input.setSingleLine(true)
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI)
    input.setImeOptions(EditorInfo.IME_ACTION_DONE)
    input.setTextColor(Palette.Ink)
    input.setHint(BaseUrl.Default.value)
    input.setHintTextColor(Palette.Faint)
    if fresh then input.setText(app.settings.baseUrl.value)
    body.addView(input, Ui.wide())

    val error = Ui.text(this, 14f, Palette.Silent, Ui.Medium)
    Ui.announced(error)
    Ui.gone(error, hidden = true)
    body.addView(error, Ui.wide())
    val line = Ui.text(this, 14f, Palette.Muted)
    Ui.announced(line)
    Ui.gone(line, hidden = true)
    result = Some(line)

    def typed(): Option[BaseUrl] =
      BaseUrl.parse(input.getText.toString) match
        case Left(why) =>
          Ui.say(error, why)
          Ui.gone(error, hidden = false)
          None
        case Right(url) =>
          Ui.gone(error, hidden = true)
          Some(url)

    val buttons = Ui.row(this)
    buttons.setPadding(0, Ui.px(this, 12f), 0, Ui.px(this, 8f))
    buttons.addView(Ui.pill(this, "Save", primary = true)(() => typed().foreach(save)), gap())
    buttons.addView(Ui.pill(this, "Test", primary = false)(() => typed().foreach(app.feed.probe)), gap())
    buttons.addView(Ui.pill(this, "Emulator", primary = false)(() => input.setText(BaseUrl.Default.value)), gap())
    body.addView(buttons, Ui.wide())
    body.addView(line, Ui.wide())
    input.setOnEditorActionListener { (_, action, _) =>
      if action == EditorInfo.IME_ACTION_DONE then typed().foreach(save)
      action == EditorInfo.IME_ACTION_DONE
    }

    val help = Ui.text(this, 14f, Palette.Muted)
    help.setLineSpacing(0f, 1.25f)
    help.setText(SettingsActivity.Help)
    val helpParams = Ui.wide()
    helpParams.topMargin = Ui.px(this, 20f)
    body.addView(help, helpParams)
    root

  private def gap(): LinearLayout.LayoutParams = Ui.wrap(Ui.px(this, 8f))

  private def save(url: BaseUrl): Unit =
    if url != app.settings.baseUrl then
      app.settings.save(url)
      app.feed.reset()
    finish()

  private def render(): Unit =
    result.foreach { view =>
      val line = app.feed.probeState.line
      line.foreach { (words, colour) =>
        Ui.say(view, words)
        view.setTextColor(colour)
      }
      Ui.gone(view, line.isEmpty)
    }

object SettingsActivity:
  /** The emulator alias, then adb reverse, then Wi-Fi: the order a person tries them in. */
  private val Help: String =
    "The app reads the chillmate dashboard over HTTP, GET only. Use the dashboard's port: " +
      s"CHILLMATE_PANEL_PORT in platform/.env, ${StatusText.PanelPort} if it is not set. The examples use 5175.\n\n" +
      "Emulator button: http://10.0.2.2:5175, the emulator's name for your computer.\n\n" +
      "Emulator or phone on USB: on the computer, run adb reverse tcp:5175 tcp:5175, then use " +
      "http://127.0.0.1:5175.\n\n" +
      "Phone on the same Wi-Fi: http://<your computer's numeric LAN IP>:5175. The " +
      "dashboard refuses names such as pc.local. Set CHILLMATE_PANEL_HOST=0.0.0.0 in platform/.env, run " +
      "docker compose up -d panel, and let the port through the firewall."
