package com.worxbend.chillmate.platform.http

final case class PageRequest(size: Int, token: Option[String]):
  require(
    size >= 1 && size <= Paging.MaxPageSize,
    s"PageRequest size must be between 1 and ${Paging.MaxPageSize}, got $size.",
  )
