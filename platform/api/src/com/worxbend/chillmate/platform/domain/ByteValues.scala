package com.worxbend.chillmate.platform.domain

import java.util.Arrays

/** Structural equality and hashing for byte-array domain fields. */
private[domain] object ByteValues:
  def same(left: Array[Byte], right: Array[Byte]): Boolean =
    Arrays.equals(left, right)

  def sameOption(left: Option[Array[Byte]], right: Option[Array[Byte]]): Boolean =
    (left, right) match
      case (None, None)       => true
      case (Some(a), Some(b)) => Arrays.equals(a, b)
      case _                  => false

  def hash(bytes: Array[Byte]): Int =
    Arrays.hashCode(bytes)

  def hashOption(bytes: Option[Array[Byte]]): Int =
    bytes.fold(0)(Arrays.hashCode)
