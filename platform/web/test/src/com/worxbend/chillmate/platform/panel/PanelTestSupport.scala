package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.scalajs.js

/** Shared fake DOM harness, room fixtures, and microtask helpers for web/test suites. */
private[panel] object PanelTestSupport:
  val Now: Double = 1_800_000_000_000d
  val DefaultHub: String = "hubs/home"
  val DefaultMac: String = "A4:C1:38:00:00:01"

  def room(name: String, temperature: Double = 21d, ageSeconds: Double = 5d): Room =
    roomWithReadings(
      name,
      Vector(Reading(Gauge.Temperature, temperature, Now), Reading(Gauge.Age, ageSeconds, Now)),
    )

  def roomWithReadings(
      name: String,
      readings: Vector[Reading],
      hub: String = DefaultHub,
      mac: String = DefaultMac,
  ): Room =
    Room(RoomId(s"$hub/sensors/$name"), hub, name, mac, readings)

  def flushMicrotasks(): Future[Unit] =
    val done = Promise[Unit]()
    val _ = js.timers.setTimeout(0)(done.success(()))
    done.future

  class FakeClassList extends js.Object:
    val classes: js.Array[String] = js.Array()

    def add(name: String): Unit =
      if !classes.contains(name) then
        val _ = classes.push(name)

    def remove(name: String): Unit =
      val idx = classes.indexOf(name)
      if idx >= 0 then
        val _ = classes.splice(idx, 1)

    def contains(name: String): Boolean =
      classes.contains(name)

  class FakeNode(val tag: String) extends js.Object:
    val attrs: js.Dictionary[String] = js.Dictionary.empty[String]
    var children: js.Array[FakeNode] = js.Array()
    val listeners: js.Dictionary[js.Array[js.Function1[js.Any, Unit]]] = js.Dictionary.empty
    val classList: FakeClassList = new FakeClassList()
    var textContent: String = ""
    var id: String = ""
    var `type`: String = ""
    var focusedWith: js.UndefOr[js.Dynamic] = js.undefined
    var focusCalls: Int = 0
    var replaceChildrenCalls: Int = 0
    var rectWidth: Double = 600d

    def setAttribute(name: String, value: String): Unit =
      attrs(name) = value

    def getAttribute(name: String): String =
      attrs.getOrElse(name, null)

    def contains(other: js.Any): Boolean =
      (other.asInstanceOf[AnyRef] eq this) || children.exists(_.contains(other))

    def appendChild(child: FakeNode): FakeNode =
      val _ = children.push(child)
      child

    def replaceChildren(next: FakeNode*): Unit =
      replaceChildrenCalls += 1
      children = js.Array(next*)

    def querySelectorAll(selector: String): js.Dynamic =
      val matched =
        if selector == s"[${Html.KeyAttribute}]" then
          js.Array(children.toVector.flatMap(_.findAll(_.attrs.contains(Html.KeyAttribute)))*)
        else js.Array[FakeNode]()
      js.Dynamic.literal(
        length = matched.length,
        item = (index: Int) => matched(index),
      )

    def focus(options: js.UndefOr[js.Dynamic] = js.undefined): Unit =
      focusCalls += 1
      focusedWith = options

    def addEventListener(eventType: String, listener: js.Function1[js.Any, Unit]): Unit =
      val _ = listeners.getOrElseUpdate(eventType, js.Array()).push(listener)

    def removeEventListener(eventType: String, listener: js.Function1[js.Any, Unit]): Unit =
      listeners.get(eventType).foreach { arr =>
        val idx = arr.indexOf(listener)
        if idx >= 0 then
          val _ = arr.splice(idx, 1)
      }

    def getBoundingClientRect(): js.Dynamic =
      js.Dynamic.literal(left = 0d, width = rectWidth)

    def listenerCount(eventType: String): Int =
      listeners.get(eventType).map(_.length).getOrElse(0)

    def dispatch(eventType: String, event: js.Any = js.Dynamic.literal()): Unit =
      listeners.get(eventType).foreach(_.toArray.foreach(fn => fn(event)))

    def findAll(predicate: FakeNode => Boolean): Vector[FakeNode] =
      val self = if predicate(this) then Vector(this) else Vector.empty
      self ++ children.toVector.flatMap(_.findAll(predicate))

    def allText: String =
      if children.isEmpty then textContent
      else textContent + children.toVector.map(_.allText).mkString

  class FakeDialog(asyncClose: Boolean) extends FakeNode("dialog"):
    var open: Boolean = false
    var showModalCalls: Int = 0
    var closeCalls: Int = 0
    var failNextClose: Option[Throwable] = None

    def showModal(): Unit =
      showModalCalls += 1
      open = true

    def close(): Unit =
      closeCalls += 1
      failNextClose match
        case Some(error) =>
          failNextClose = None
          throw error
        case None =>
          if open then
            open = false
            if asyncClose then
              val _ = js.timers.setTimeout(0)(dispatch("close", js.Dynamic.literal()))
            else dispatch("close", js.Dynamic.literal())

    override def getBoundingClientRect(): js.Dynamic =
      js.Dynamic.literal(left = 100d, right = 500d, top = 80d, bottom = 480d)

  def fakeDocument(
      active: FakeNode = new FakeNode("body"),
      elementsById: Map[String, FakeNode] = Map.empty,
  ): js.Dynamic =
    js.Dynamic.literal(
      activeElement = active,
      createElement = (tag: String) => new FakeNode(tag),
      createElementNS = (_: String, tag: String) => new FakeNode(tag),
      createTextNode = (text: String) => {
        val node = new FakeNode("#text")
        node.textContent = text
        node
      },
      getElementById = (id: String) => elementsById.get(id).orNull,
    )

  def withFakeDom[A](
      active: FakeNode = new FakeNode("body"),
      elementsById: Map[String, FakeNode] = Map.empty,
  )(body: => A): A =
    val globalThis = js.Dynamic.global.globalThis
    val prevDoc = globalThis.document
    val prevElement = globalThis.Element
    val prevHtmlElement = globalThis.HTMLElement
    val fakeCtor = js.constructorOf[FakeNode]
    globalThis.Element = fakeCtor
    globalThis.HTMLElement = fakeCtor
    globalThis.document = fakeDocument(active, elementsById)
    try body
    finally
      globalThis.document = prevDoc
      globalThis.Element = prevElement
      globalThis.HTMLElement = prevHtmlElement

  final class FakePageEnv(initialHash: String = "", asyncClose: Boolean = false):
    var hash: String = initialHash
    var replaceStateUrls: Vector[String] = Vector.empty
    var registeredIntervals: Vector[Int] = Vector.empty
    var clearedIntervals: Vector[Int] = Vector.empty
    var onSetInterval: (() => Unit, Int) => Unit = (_, _) => ()
    private val windowListeners = js.Dictionary.empty[js.Array[js.Function1[js.Any, Unit]]]
    private var nextIntervalId = 0

    val clockEl: FakeNode = new FakeNode("div")
    val dayEl: FakeNode = new FakeNode("div")
    val summaryEl: FakeNode = new FakeNode("div")
    val statusEl: FakeNode = new FakeNode("div")
    val roomsEl: FakeNode = new FakeNode("div")
    val dialog: FakeDialog = new FakeDialog(asyncClose)
    val liveEl: FakeNode = new FakeNode("div")
    val chartEl: FakeNode = new FakeNode("div")

    val shell: PageShell = PageShell(
      clockEl.asInstanceOf[dom.Element],
      dayEl.asInstanceOf[dom.Element],
      summaryEl.asInstanceOf[dom.Element],
      statusEl.asInstanceOf[dom.Element],
      roomsEl.asInstanceOf[dom.Element],
    )
    val sheet: SheetSlots = SheetSlots(
      dialog.asInstanceOf[dom.html.Dialog],
      liveEl.asInstanceOf[dom.Element],
      chartEl.asInstanceOf[dom.Element],
    )

    def windowListenerCount(eventType: String): Int =
      windowListeners.get(eventType).map(_.length).getOrElse(0)

    def dispatchWindow(eventType: String, event: js.Any = js.Dynamic.literal()): Unit =
      windowListeners.get(eventType).foreach(_.toArray.foreach(fn => fn(event)))

    def withGlobals[A](body: => Future[A])(using ExecutionContext): Future[A] =
      val globalThis = js.Dynamic.global.globalThis
      val saved = SavedGlobals(
        globalThis.document,
        globalThis.window,
        globalThis.Element,
        globalThis.HTMLElement,
      )
      installGlobals(globalThis)
      val future =
        try body
        catch
          case err: Throwable =>
            restoreGlobals(globalThis, saved)
            throw err
      future.andThen { _ => restoreGlobals(globalThis, saved) }

    private final case class SavedGlobals(
        document: js.Dynamic,
        window: js.Dynamic,
        element: js.Dynamic,
        htmlElement: js.Dynamic,
    )

    private def installGlobals(globalThis: js.Dynamic): Unit =
      val fakeCtor = js.constructorOf[FakeNode]
      globalThis.Element = fakeCtor
      globalThis.HTMLElement = fakeCtor
      globalThis.document = fakeDocument()
      globalThis.window = fakeWindow()

    private def fakeWindow(): js.Dynamic =
      val env = this
      val locationObj = js.Dynamic.literal()
      val _ = js.Object.defineProperty(
        locationObj.asInstanceOf[js.Object],
        "hash",
        new js.PropertyDescriptor {
          get = js.defined(() => env.hash)
          set = js.defined((v: Any) => env.hash = v.toString)
          configurable = true
        },
      )
      js.Dynamic.literal(
        location = locationObj,
        history = js.Dynamic.literal(
          replaceState = (_: js.Any, _: String, url: String) => {
            env.replaceStateUrls = env.replaceStateUrls :+ url
            env.hash = url
          }
        ),
        addEventListener = (eventType: String, listener: js.Function1[js.Any, Unit]) => {
          val _ = windowListeners.getOrElseUpdate(eventType, js.Array()).push(listener)
        },
        removeEventListener = (eventType: String, listener: js.Function1[js.Any, Unit]) => {
          windowListeners.get(eventType).foreach { arr =>
            val idx = arr.indexOf(listener)
            if idx >= 0 then
              val _ = arr.splice(idx, 1)
          }
        },
        setInterval = (fn: js.Function0[Unit], _: Double) => {
          nextIntervalId += 1
          registeredIntervals = registeredIntervals :+ nextIntervalId
          onSetInterval(() => fn(), nextIntervalId)
          nextIntervalId
        },
        clearInterval = (id: Int) => {
          clearedIntervals = clearedIntervals :+ id
        },
      )

    private def restoreGlobals(globalThis: js.Dynamic, saved: SavedGlobals): Unit =
      globalThis.document = saved.document
      globalThis.window = saved.window
      globalThis.Element = saved.element
      globalThis.HTMLElement = saved.htmlElement
