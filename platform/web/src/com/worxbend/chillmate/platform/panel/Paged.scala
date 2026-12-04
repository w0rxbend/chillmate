package com.worxbend.chillmate.platform.panel

/** One list on the screen: the rows so far, the token of the next page, and the load phase. */
private[panel] final case class Paged[A](rows: Vector[A], token: Option[String], phase: Phase):
  def begin: Paged[A] = copy(phase = Phase.Loading)

  def received(step: PageStep, page: Vector[A], next: Option[String]): Paged[A] =
    step match
      case PageStep.First    => Paged(page, next, Phase.Ready)
      case PageStep.After(_) => Paged(rows ++ page, next, Phase.Ready)

  def failed(status: Option[Int]): Paged[A] = copy(phase = Phase.Failed(status))

  def cleared: Paged[A] = copy(rows = Vector.empty, token = None)

  def settled: Paged[A] = copy(phase = Phase.Ready)

  /** The next page is offered only while the list is idle. */
  def nextStep: Option[PageStep] =
    if phase == Phase.Ready then token.map(PageStep.After(_)) else None

private[panel] object Paged:
  def empty[A](phase: Phase): Paged[A] = Paged(Vector.empty, None, phase)
