package com.worxbend.chillmate.platform.dash

object OriginChoice:
  val DefaultOrigin: String = "http://127.0.0.1:8080"

  /** The command-line arguments, or the default origin when none is given. */
  def withDefault(args: Array[String]): Array[String] =
    if args.isEmpty then Array(DefaultOrigin) else args

  def pick(args: Array[String]): String = args.headOption.getOrElse(DefaultOrigin)

  def parse(raw: String): Either[DashFailure, Origin] = Origin.parse(raw).toRight(DashFailure.BadOrigin)
