package chillmate.platform.parse

import chillmate.platform.domain.Families
import chillmate.platform.domain.GaugeSample

enum ParseOutcome:
  case Accepted(samples: Vector[GaugeSample])
  case Rejected

trait ExpositionParser:
  def parse(body: String): ParseOutcome

final class PrometheusTextParser extends ExpositionParser:
  def parse(body: String): ParseOutcome =
    val lines = body.split("\n", -1).toVector
    val parsed = lines.map(parseLine)
    if parsed.exists(_.isLeft) then ParseOutcome.Rejected
    else ParseOutcome.Accepted(parsed.collect { case Right(Some(sample)) => sample })

  private def parseLine(raw: String): Either[Unit, Option[GaugeSample]] =
    val line = stripCarriage(raw)
    if line.trim.isEmpty || line.trim.startsWith("#") then Right(None)
    else sampleLine(line.trim)

  private def stripCarriage(line: String): String =
    if line.endsWith("\r") then line.substring(0, line.length - 1) else line

  private def sampleLine(line: String): Either[Unit, Option[GaugeSample]] =
    val nameEnd = metricEnd(line)
    if nameEnd == 0 then Left(())
    else
      val metric = line.substring(0, nameEnd)
      val rest = line.substring(nameEnd).dropWhile(_.isWhitespace)
      val labeled =
        if rest.startsWith("{") then labels(rest)
        else Right((Map.empty[String, String], rest))
      labeled.flatMap { case (labels, after) =>
        val valueText = after.dropWhile(_.isWhitespace)
        number(valueText).flatMap { value =>
          if !Families.known.contains(metric) then Right(None)
          else knownSample(metric, labels, value)
        }
      }

  private def metricEnd(line: String): Int =
    if line.isEmpty || !metricStart(line.charAt(0)) then 0
    else
      val end = line.indexWhere(char => !metricBody(char))
      if end < 0 then line.length else end

  private def metricStart(char: Char): Boolean =
    char.isLetter || char == '_' || char == ':'

  private def metricBody(char: Char): Boolean =
    metricStart(char) || char.isDigit

  private def labels(rest: String): Either[Unit, (Map[String, String], String)] =
    readLabels(rest, 1, Map.empty)

  private def readLabels(
      text: String,
      index: Int,
      found: Map[String, String]
  ): Either[Unit, (Map[String, String], String)] =
    if index >= text.length then Left(())
    else
      val skipped = skipComma(text, index)
      if skipped >= text.length then Left(())
      else if text.charAt(skipped) == '}' then Right((found, text.substring(skipped + 1)))
      else
        readOne(text, skipped) match
          case Left(()) => Left(())
          case Right((name, value, next)) =>
            readLabels(text, next, found.updated(name, value))

  private def skipComma(text: String, index: Int): Int =
    val spaces = index + text.substring(index).takeWhile(_.isWhitespace).length
    if spaces < text.length && text.charAt(spaces) == ',' then
      spaces + 1 + text.substring(spaces + 1).takeWhile(_.isWhitespace).length
    else spaces

  private def readOne(text: String, index: Int): Either[Unit, (String, String, Int)] =
    val nameEnd = index + text.substring(index).takeWhile(labelName).length
    if nameEnd == index || nameEnd >= text.length || text.charAt(nameEnd) != '=' then Left(())
    else if nameEnd + 1 >= text.length || text.charAt(nameEnd + 1) != '"' then Left(())
    else quoted(text, nameEnd + 2).map { case (value, next) => (text.substring(index, nameEnd), value, next) }

  private def labelName(char: Char): Boolean = char.isLetter || char.isDigit || char == '_'

  private def quoted(text: String, start: Int): Either[Unit, (String, Int)] =
    val end = text.indexOf('"', start)
    if end < 0 then Left(())
    else
      val value = text.substring(start, end)
      if value.exists(char => char == '\\' || char == '\n' || char == '"') then Left(())
      else Right((value, end + 1))

  private def number(text: String): Either[Unit, Double] =
    if text.isEmpty || text.exists(_.isWhitespace) then Left(())
    else
      try
        val value = text.toDouble
        if value.isFinite then Right(value) else Left(())
      catch case _: NumberFormatException => Left(())

  private def knownSample(
      metric: String,
      labels: Map[String, String],
      value: Double
  ): Either[Unit, Option[GaugeSample]] =
    (labels.get("name"), labels.get("mac")) match
      case (Some(name), Some(mac))
          if name.nonEmpty && mac.nonEmpty && name.length <= 128 && mac.length <= 64 =>
        Right(Some(GaugeSample(metric, name, mac, value)))
      case _ => Left(())
