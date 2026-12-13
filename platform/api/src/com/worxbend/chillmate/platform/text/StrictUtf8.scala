package com.worxbend.chillmate.platform.text

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** UTF-8 decoding that rejects malformed input instead of replacing it. */
object StrictUtf8:
  /** None when the bytes are null or not valid UTF-8. */
  def decode(bytes: Array[Byte]): Option[String] =
    if bytes == null then None
    else
      val decoder = StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
      try Some(decoder.decode(ByteBuffer.wrap(bytes)).toString)
      catch case _: CharacterCodingException => None
