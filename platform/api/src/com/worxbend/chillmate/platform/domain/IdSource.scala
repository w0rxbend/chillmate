package com.worxbend.chillmate.platform.domain

import java.util.HexFormat

trait IdSource:
  def resourceId(): ResourceId
  def sensorToken(): String
  def pageToken(): String
  def requestId(): String

object IdSource:
  val ResourceIdChars: Int = 20
  val SensorTokenBytes: Int = 10
  val PageTokenBytes: Int = 32
  val RequestIdBytes: Int = 8

  private val LowerHex: HexFormat = HexFormat.of()

  def hex(bytes: Array[Byte]): String = LowerHex.formatHex(bytes)
