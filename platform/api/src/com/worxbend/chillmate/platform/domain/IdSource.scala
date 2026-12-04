package com.worxbend.chillmate.platform.domain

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

  def hex(bytes: Array[Byte]): String = bytes.map(byte => f"${byte & 0xff}%02x").mkString
