package com.worxbend.chillmate.platform.parse

import com.worxbend.chillmate.platform.domain.Families
import com.worxbend.chillmate.platform.domain.GaugeSample

import scala.annotation.tailrec
import scala.collection.mutable

final class PrometheusTextParser extends ExpositionParser:
  import PrometheusTextParser.*

  def parse(body: String): ParseOutcome =
    parseLines(body, 0, Vector.newBuilder[GaugeSample])

  @tailrec
  private def parseLines(
      body: String,
      lineStart: Int,
      samples: mutable.Builder[GaugeSample, Vector[GaugeSample]]
  ): ParseOutcome =
    val newline = body.indexOf('\n', lineStart)
    val lineEnd = if newline < 0 then body.length else newline
    val contentEnd =
      if lineEnd > lineStart && body.charAt(lineEnd - 1) == '\r' then lineEnd - 1
      else lineEnd
    parseLine(body, lineStart, contentEnd) match
      case Left(()) => ParseOutcome.Rejected
      case Right(sample) =>
        sample.foreach(samples.addOne)
        if newline < 0 then ParseOutcome.Accepted(samples.result())
        else parseLines(body, newline + 1, samples)

  private def parseLine(body: String, start: Int, end: Int): Either[Unit, Option[GaugeSample]] =
    val trimmedStart = skipAsciiSpaces(body, start, end)
    if trimmedStart >= end || body.charAt(trimmedStart) == '#' then Right(None)
    else
      val trimmedEnd = trimRightAsciiSpaces(body, trimmedStart, end)
      sampleLine(body.substring(trimmedStart, trimmedEnd))

  private def sampleLine(line: String): Either[Unit, Option[GaugeSample]] =
    val nameEnd = metricEnd(line)
    if nameEnd == 0 || nameEnd >= line.length then Left(())
    else
      val metric = line.substring(0, nameEnd)
      val afterMetric = line.charAt(nameEnd)
      if afterMetric == '{' then parseLabeledSample(line, metric, nameEnd)
      else if isAsciiSpace(afterMetric) then
        val next = skipAsciiSpaces(line, nameEnd, line.length)
        if next >= line.length then Left(())
        else if line.charAt(next) == '{' then parseLabeledSample(line, metric, next)
        else finishSample(metric, Map.empty, line.substring(next))
      else Left(())

  private def parseLabeledSample(
      line: String,
      metric: String,
      openBrace: Int
  ): Either[Unit, Option[GaugeSample]] =
    parseLabels(line, openBrace).flatMap { case (labels, afterBrace) =>
      if afterBrace >= line.length || !isAsciiSpace(line.charAt(afterBrace)) then Left(())
      else
        val valueStart = skipAsciiSpaces(line, afterBrace, line.length)
        finishSample(metric, labels, line.substring(valueStart))
    }

  private def finishSample(
      metric: String,
      labels: Map[String, String],
      valueText: String
  ): Either[Unit, Option[GaugeSample]] =
    parseNumber(valueText).flatMap { value =>
      if !Families.known.contains(metric) then Right(None)
      else knownSample(metric, labels, value)
    }

  private def metricEnd(line: String): Int =
    if line.isEmpty || !isMetricStart(line.charAt(0)) then 0
    else advanceWhile(line, 1, line.length, isMetricBody)

  private def parseLabels(line: String, openBrace: Int): Either[Unit, (Map[String, String], Int)] =
    val first = skipAsciiSpaces(line, openBrace + 1, line.length)
    if first >= line.length then Left(())
    else if line.charAt(first) == '}' then Right((Map.empty, first + 1))
    else readLabels(line, first, Map.empty)

  @tailrec
  private def readLabels(
      text: String,
      index: Int,
      found: Map[String, String]
  ): Either[Unit, (Map[String, String], Int)] =
    readLabel(text, index) match
      case Left(())                                    => Left(())
      case Right((name, _, _)) if found.contains(name) => Left(())
      case Right((name, labelValue, afterQuote)) =>
        val updated = found.updated(name, labelValue)
        val delim = skipAsciiSpaces(text, afterQuote, text.length)
        if delim >= text.length then Left(())
        else if text.charAt(delim) == '}' then Right((updated, delim + 1))
        else if text.charAt(delim) != ',' then Left(())
        else
          val next = skipAsciiSpaces(text, delim + 1, text.length)
          if next >= text.length then Left(())
          else if text.charAt(next) == '}' then Right((updated, next + 1))
          else readLabels(text, next, updated)

  private def readLabel(text: String, index: Int): Either[Unit, (String, String, Int)] =
    if index >= text.length || !isLabelStart(text.charAt(index)) then Left(())
    else
      val nameEnd = advanceWhile(text, index + 1, text.length, isLabelBody)
      val eqIndex = skipAsciiSpaces(text, nameEnd, text.length)
      if eqIndex >= text.length || text.charAt(eqIndex) != '=' then Left(())
      else
        val quoteIndex = skipAsciiSpaces(text, eqIndex + 1, text.length)
        if quoteIndex >= text.length || text.charAt(quoteIndex) != '"' then Left(())
        else
          readQuoted(text, quoteIndex + 1).map { case (labelValue, next) =>
            (text.substring(index, nameEnd), labelValue, next)
          }

  private def readQuoted(text: String, start: Int): Either[Unit, (String, Int)] =
    val end = text.indexOf('"', start)
    if end < 0 || hasForbiddenLabelChar(text, start, end) then Left(())
    else Right((text.substring(start, end), end + 1))

  private def parseNumber(text: String): Either[Unit, Double] =
    if !NumberRegex.matches(text) then Left(())
    else text.toDoubleOption.filter(_.isFinite).toRight(())

  private def knownSample(
      metric: String,
      labels: Map[String, String],
      value: Double
  ): Either[Unit, Option[GaugeSample]] =
    (labels.get("name"), labels.get("mac")) match
      case (Some(name), Some(mac))
          if name.nonEmpty && mac.nonEmpty && name.length <= MaxDisplayNameLength && mac.length <= MaxMacLength =>
        Right(Some(GaugeSample(metric, name, mac, value)))
      case _ => Left(())

object PrometheusTextParser:
  private val MaxDisplayNameLength = 128
  private val MaxMacLength = 64
  private val NumberRegex = """[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?""".r

  private def isAsciiLetter(char: Char): Boolean =
    (char >= 'a' && char <= 'z') || (char >= 'A' && char <= 'Z')

  private def isAsciiDigit(char: Char): Boolean =
    char >= '0' && char <= '9'

  private def isAsciiSpace(char: Char): Boolean =
    char == ' ' || char == '\t'

  private def isMetricStart(char: Char): Boolean =
    isAsciiLetter(char) || char == '_' || char == ':'

  private def isMetricBody(char: Char): Boolean =
    isMetricStart(char) || isAsciiDigit(char)

  private def isLabelStart(char: Char): Boolean =
    isAsciiLetter(char) || char == '_'

  private def isLabelBody(char: Char): Boolean =
    isLabelStart(char) || isAsciiDigit(char)

  @tailrec
  private def advanceWhile(text: String, index: Int, end: Int, predicate: Char => Boolean): Int =
    if index < end && predicate(text.charAt(index)) then advanceWhile(text, index + 1, end, predicate)
    else index

  private def skipAsciiSpaces(text: String, index: Int, end: Int): Int =
    advanceWhile(text, index, end, isAsciiSpace)

  @tailrec
  private def trimRightAsciiSpaces(text: String, start: Int, end: Int): Int =
    if end > start && isAsciiSpace(text.charAt(end - 1)) then trimRightAsciiSpaces(text, start, end - 1)
    else end

  @tailrec
  private def hasForbiddenLabelChar(text: String, index: Int, end: Int): Boolean =
    if index >= end then false
    else
      val char = text.charAt(index)
      if char == '\\' || char == '\u0000' then true
      else hasForbiddenLabelChar(text, index + 1, end)
