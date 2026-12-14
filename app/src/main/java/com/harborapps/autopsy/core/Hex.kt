package com.harborapps.autopsy.core

object Hex {
    fun isHex(s: String): Boolean =
        s.isNotEmpty() && s.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }

    /** Parses "7E 8A 01" or "7E8A01" into bytes. Throws on odd length / bad chars. */
    fun parse(s: String): ByteArray {
        val c = s.filterNot { it.isWhitespace() }
        require(c.length % 2 == 0 && (c.isEmpty() || isHex(c))) { "Bad hex: $s" }
        return ByteArray(c.length / 2) { c.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}

fun ByteArray.hex(sep: String = " "): String = joinToString(sep) { "%02X".format(it.toInt() and 0xFF) }
fun Byte.u(): Int = toInt() and 0xFF
fun Int.hex2(): String = "%02X".format(this and 0xFF)
fun Long.hexId(bits29: Boolean): String = if (bits29) "%08X".format(this) else "%03X".format(this)
