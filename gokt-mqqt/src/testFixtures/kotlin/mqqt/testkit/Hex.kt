package mqqt.testkit

import go.encoding.hex.decodeString
import go.encoding.hex.encodeToString
import go.strings.replaceAll

/** `hex("10 0c 00 04")`: bytes written as hex pairs, spaces ignored. */
fun hex(s: String): ByteArray = decodeString(replaceAll(s, " ", ""))

fun ByteArray.toHex(): String = encodeToString(this)
