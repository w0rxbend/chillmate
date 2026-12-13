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
      samples: mutable.Builder[GaugeSample, Vector[GaugeSample]],
  ): ParseOutcome =
    val newline = body.indexOf('\n', lineStart)
    val lineEnd = if newline < 0 then body.length else newline
    val contentEnd =
      if lineEnd > lineStart && body.charAt(lineEnd - 1) == '\r' then lineEnd - 1
      else lineEnd
    parseLine(body, lineStart, contentEnd) match
      case LineOutcome.Invalid => ParseOutcome.Rejected
      case LineOutcome.Ignored =>
        if newline < 0 then ParseOutcome.Accepted(samples.result())
        else parseLines(body, newline + 1, samples)
      case LineOutcome.Sample(gauge) =>
        val _ = samples.addOne(gauge)
        if newline < 0 then ParseOutcome.Accepted(samples.result())
        else parseLines(body, newline + 1, samples)

  private def parseLine(body: String, start: Int, end: Int): LineOutcome =
    val trimmedStart = skipAsciiSpaces(body, start, end)
    if trimmedStart >= end || body.charAt(trimmedStart) == '#' then LineOutcome.Ignored
    else
      val trimmedEnd = trimRightAsciiSpaces(body, trimmedStart, end)
      sampleLine(body.substring(trimmedStart, trimmedEnd))

  private def sampleLine(line: String): LineOutcome =
    val nameEnd = metricEnd(line)
    if nameEnd == 0 || nameEnd >= line.length then LineOutcome.Invalid
    else
      val metric = line.substring(0, nameEnd)
      val afterMetric = line.charAt(nameEnd)
      if afterMetric == '{' then parseLabeledSample(line, metric, nameEnd)
      else if isAsciiSpace(afterMetric) then parseSpacedSample(line, metric, nameEnd)
      else LineOutcome.Invalid

  private def parseSpacedSample(line: String, metric: String, spaceStart: Int): LineOutcome =
    val next = skipAsciiSpaces(line, spaceStart, line.length)
    if next >= line.length then LineOutcome.Invalid
    else if line.charAt(next) == '{' then parseLabeledSample(line, metric, next)
    else finishSample(metric, Map.empty, line.substring(next))

  private def parseLabeledSample(line: String, metric: String, openBrace: Int): LineOutcome =
    parseLabels(line, openBrace) match
      case None => LineOutcome.Invalid
      case Some(ParsedLabels(labels, afterBrace)) =>
        if afterBrace >= line.length || !isAsciiSpace(line.charAt(afterBrace)) then LineOutcome.Invalid
        else
          val valueStart = skipAsciiSpaces(line, afterBrace, line.length)
          finishSample(metric, labels, line.substring(valueStart))

  private def finishSample(metric: String, labels: Map[String, String], valueText: String): LineOutcome =
    parseNumber(valueText) match
      case None                                        => LineOutcome.Invalid
      case Some(_) if !Families.known.contains(metric) => LineOutcome.Ignored
      case Some(value)                                 => knownSample(metric, labels, value)

  private def metricEnd(line: String): Int =
    if line.isEmpty || !isMetricStart(line.charAt(0)) then 0
    else advanceWhile(line, 1, line.length, isMetricBody)

  private def parseLabels(line: String, openBrace: Int): Option[ParsedLabels] =
    val first = skipAsciiSpaces(line, openBrace + 1, line.length)
    if first >= line.length then None
    else if line.charAt(first) == '}' then Some(ParsedLabels(Map.empty, first + 1))
    else readLabels(line, first, Map.empty)

  @tailrec
  private def readLabels(text: String, index: Int, found: Map[String, String]): Option[ParsedLabels] =
    readLabel(text, index) match
      case None                                       => None
      case Some(label) if found.contains(label.name)  => None
      case Some(ParsedLabel(name, value, afterQuote)) =>
        val updated = found.updated(name, value)
        nextLabelDelim(text, afterQuote) match
          case LabelDelim.Invalid         => None
          case LabelDelim.Done(nextIndex) => Some(ParsedLabels(updated, nextIndex))
          case LabelDelim.Next(nextIndex) => readLabels(text, nextIndex, updated)

  private def nextLabelDelim(text: String, afterQuote: Int): LabelDelim =
    val delim = skipAsciiSpaces(text, afterQuote, text.length)
    if delim >= text.length then LabelDelim.Invalid
    else if text.charAt(delim) == '}' then LabelDelim.Done(delim + 1)
    else if text.charAt(delim) != ',' then LabelDelim.Invalid
    else
      val next = skipAsciiSpaces(text, delim + 1, text.length)
      if next >= text.length then LabelDelim.Invalid
      else if text.charAt(next) == '}' then LabelDelim.Done(next + 1)
      else LabelDelim.Next(next)

  private def readLabel(text: String, index: Int): Option[ParsedLabel] =
    for
      nameEnd <- readLabelNameEnd(text, index)
      eqIndex <- expectAfterSpaces(text, nameEnd, '=')
      quoteIndex <- expectAfterSpaces(text, eqIndex + 1, '"')
      (labelValue, next) <- readQuoted(text, quoteIndex + 1)
    yield ParsedLabel(text.substring(index, nameEnd), labelValue, next)

  private def readLabelNameEnd(text: String, index: Int): Option[Int] =
    if index >= text.length || !isLabelStart(text.charAt(index)) then None
    else Some(advanceWhile(text, index + 1, text.length, isLabelBody))

  private def expectAfterSpaces(text: String, start: Int, expected: Char): Option[Int] =
    val pos = skipAsciiSpaces(text, start, text.length)
    Option.when(pos < text.length && text.charAt(pos) == expected)(pos)

  private def readQuoted(text: String, start: Int): Option[(String, Int)] =
    val end = text.indexOf('"', start)
    if end < 0 || hasForbiddenLabelChar(text, start, end) then None
    else Some((text.substring(start, end), end + 1))

  private def parseNumber(text: String): Option[Double] =
    if !NumberRegex.matches(text) then None
    else text.toDoubleOption.filter(_.isFinite)

  private def knownSample(metric: String, labels: Map[String, String], value: Double): LineOutcome =
    (labels.get("name"), labels.get("mac")) match
      case (Some(name), Some(mac))
          if name.nonEmpty && mac.nonEmpty && name.length <= MaxDisplayNameLength && mac.length <= MaxMacLength =>
        LineOutcome.Sample(GaugeSample(metric, name, mac, value))
      case _ => LineOutcome.Invalid

object PrometheusTextParser:
  private val MaxDisplayNameLength = 128
  private val MaxMacLength = 64
  private val NumberRegex = """[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?""".r

  private enum LineOutcome:
    case Ignored
    case Sample(gauge: GaugeSample)
    case Invalid

  private final case class ParsedLabel(name: String, value: String, nextIndex: Int)
  private final case class ParsedLabels(labels: Map[String, String], nextIndex: Int)

  private enum LabelDelim:
    case Done(nextIndex: Int)
    case Next(nextIndex: Int)
    case Invalid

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
      if char == '\\' || char == '\u0000' || char == '\r' then true
      else hasForbiddenLabelChar(text, index + 1, end)
