package com.worxbend.chillmate.platform.parse

trait ExpositionParser:
  def parse(body: String): ParseOutcome
