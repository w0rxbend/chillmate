package com.worxbend.chillmate.platform.android.core

import scala.annotation.tailrec

/** What a paged read gave. complete is false when a limit stopped it before the list ended. */
final case class Collected[A](rows: Vector[A], pages: Int, complete: Boolean)

/** Follows next_page_token through a whole list, as the web panel does. */
object Paging:
  val MaxRows: Int = 20000
  val MaxPages: Int = 200

  def all[A](
      fetch: Option[String] => Either[LoadFailure, Page[A]],
      maxRows: Int = MaxRows,
      maxPages: Int = MaxPages,
  ): Either[LoadFailure, Vector[A]] =
    collect(fetch, maxRows, maxPages).map(_.rows)

  /** Follows distinct non-empty tokens until the list ends, a page is empty, a token repeats,
    * maxRows rows arrive, or maxPages pages are read. The first failure ends the list.
    */
  def collect[A](
      fetch: Option[String] => Either[LoadFailure, Page[A]],
      maxRows: Int,
      maxPages: Int,
  ): Either[LoadFailure, Collected[A]] =
    @tailrec
    def loop(token: Option[String], rows: Vector[A], seen: Set[String], pages: Int): Either[LoadFailure, Collected[A]] =
      fetch(token) match
        case Left(failure) => Left(failure)
        case Right(page) =>
          val all = rows ++ page.rows
          val read = pages + 1
          page.token.filter(candidate => candidate.nonEmpty && page.rows.nonEmpty && !seen.contains(candidate)) match
            case Some(next) if all.length < maxRows && read < maxPages => loop(Some(next), all, seen + next, read)
            case Some(_)                                              => Right(Collected(all, read, complete = false))
            case None                                                 => Right(Collected(all, read, complete = true))

    loop(None, Vector.empty, Set.empty, 0)
