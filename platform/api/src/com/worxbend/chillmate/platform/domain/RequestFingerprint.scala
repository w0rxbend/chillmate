package com.worxbend.chillmate.platform.domain

import java.util.Objects

final case class RequestFingerprint(method: String, path: String, rawQuery: String, bodySha256: Array[Byte]):
  require(bodySha256 != null, "RequestFingerprint bodySha256 must not be null.")

  def matches(other: RequestFingerprint): Boolean =
    equals(other)

  override def equals(other: Any): Boolean =
    other match
      case that: RequestFingerprint =>
        method == that.method &&
        path == that.path &&
        rawQuery == that.rawQuery &&
        ByteValues.same(bodySha256, that.bodySha256)
      case _ => false

  override def hashCode(): Int =
    var h = Objects.hashCode(method)
    h = 31 * h + Objects.hashCode(path)
    h = 31 * h + Objects.hashCode(rawQuery)
    31 * h + ByteValues.hash(bodySha256)
