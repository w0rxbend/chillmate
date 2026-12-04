package com.worxbend.chillmate.platform.scrape

enum ReadBody:
  case Text(body: String)
  case Invalid
  case Status(code: Int)
