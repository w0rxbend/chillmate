package com.worxbend.chillmate.platform.text

import java.nio.charset.StandardCharsets
import wvlet.uni.test.UniTest

class StrictUtf8Test extends UniTest:
  private def rawBytes(values: Int*): Array[Byte] =
    values.map(_.toByte).toArray

  test("returns None for null and decodes empty, ASCII, BMP multi-byte, and supplementary emoji") {
    assert(StrictUtf8.decode(null).isEmpty)
    assert(StrictUtf8.decode(Array.emptyByteArray) == Some(""))
    assert(StrictUtf8.decode("chillmate-123".getBytes(StandardCharsets.UTF_8)) == Some("chillmate-123"))
    assert(StrictUtf8.decode("café Ω € 日本語".getBytes(StandardCharsets.UTF_8)) == Some("café Ω € 日本語"))
    assert(StrictUtf8.decode(rawBytes(0xf0, 0x9f, 0x98, 0x80)) == Some("😀"))
  }

  test("accepts U+10FFFF and rejects code points above U+10FFFF") {
    assert(StrictUtf8.decode(rawBytes(0xf4, 0x8f, 0xbf, 0xbf)) == Some("\uDBFF\uDFFF"))
    assert(StrictUtf8.decode(rawBytes(0xf4, 0x90, 0x80, 0x80)).isEmpty)
  }

  test("rejects overlong encodings, encoded UTF-16 surrogates, truncated sequences, and lone continuation bytes") {
    val malformed = Vector(
      // Overlong encodings for '/' (U+002F)
      rawBytes(0xc0, 0xaf),
      rawBytes(0xe0, 0x80, 0xaf),
      rawBytes(0xf0, 0x80, 0x80, 0xaf),
      // Encoded UTF-16 surrogates (U+D800 and U+DFFF)
      rawBytes(0xed, 0xa0, 0x80),
      rawBytes(0xed, 0xbf, 0xbf),
      // Truncated multi-byte sequences
      rawBytes(0xc3),
      rawBytes(0xe2, 0x82),
      rawBytes(0xf0, 0x9f, 0x98),
      // Lone continuation bytes
      rawBytes(0x80),
      rawBytes(0xbf),
      rawBytes('a', 0x80, 'b'),
    )
    malformed.foreach(bytes => assert(StrictUtf8.decode(bytes).isEmpty))
  }
