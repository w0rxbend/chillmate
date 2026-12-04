package com.worxbend.chillmate.platform.domain

import java.util.Arrays

final case class RequestFingerprint(method: String, path: String, rawQuery: String, bodySha256: Array[Byte]):
  def matches(other: RequestFingerprint): Boolean =
    method == other.method && path == other.path && rawQuery == other.rawQuery &&
      Arrays.equals(bodySha256, other.bodySha256)
