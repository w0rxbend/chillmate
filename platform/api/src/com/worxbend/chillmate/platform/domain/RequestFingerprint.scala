package com.worxbend.chillmate.platform.domain

import java.util.Arrays
import java.util.Objects

final case class RequestFingerprint(method: String, path: String, rawQuery: String, bodySha256: Array[Byte]):
  def matches(other: RequestFingerprint): Boolean =
    equals(other)

  override def equals(other: Any): Boolean =
    other match
      case that: RequestFingerprint =>
        method == that.method &&
        path == that.path &&
        rawQuery == that.rawQuery &&
        Arrays.equals(bodySha256, that.bodySha256)
      case _ => false

  override def hashCode(): Int =
    var h = Objects.hashCode(method)
    h = 31 * h + Objects.hashCode(path)
    h = 31 * h + Objects.hashCode(rawQuery)
    31 * h + Arrays.hashCode(bodySha256)
