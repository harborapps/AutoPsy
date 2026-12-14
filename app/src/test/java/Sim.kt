import com.harborapps.autopsy.core.*

/**
 * Behaves like an ELM327 plugged into a 2013 Ford F-150 (CAN 11-bit 500k):
 * PCM 7E0, TCM 7E1, ABS 760, BCM 726 (refuses clear: security), a KWP-only
 * module answering VW-style on 0x713→0x77D, a 29-bit module at DA28, and a
 * Toyota-style extended-address module 0x750/0x40.
 */
class SimTransport(private val clone: Boolean = false) : QueuedTransport() {
    override val kind = Transport.Kind.SIMULATOR
    override val label = "Simulator"
    override var isOpen = false
    override fun open() { isOpen = true }
    override fun close() { isOpen = false }

    var echo = true; var headers = false; var spaces = true; var caf = true; var proto = 0; var cp = 0x18
    var sh = 0x7DFL; var filterMode = "AUTO"; var cra = 0L; var cf = 0L; var cm = 0L; var responses = true
    private var lastCmd = ""
    private var pendingExtFrames: List<ByteArray> = emptyList()
    var cleared = false

    private val vin = "1FTFW1ET5DFC10312"

    override fun write(data: ByteArray) {
        val s = String(data)
        if (!s.endsWith("\r")) return // abort byte
        var cmd = s.trim().uppercase()
        if (cmd.isEmpty()) cmd = lastCmd
        lastCmd = cmd
        val out = StringBuilder()
        if (echo) out.append(cmd).append("\r")
        out.append(handle(cmd.replace(" ", "")).joinToString("\r")).append("\r\r>")
        deliver(out.toString().toByteArray())
    }

    private fun handle(c: String): List<String> {
        if (c.startsWith("AT")) return at(c.substring(2))
        if (c.startsWith("ST")) return if (clone) listOf("?") else if (c == "STI") listOf("STN1155 v4.2.1") else listOf("OK")
        if (c == "X") return listOf("?")
        if (!Hex.isHex(c)) return listOf("?")
        if (proto == 0) { proto = 6 }
        if (proto != 6 && proto != 7) return listOf("NO DATA")
        val bytes = Hex.parse(c)
        val is29 = proto == 7
        val tx = if (is29) ((cp.toLong() shl 24) or (sh and 0xFFFFFF)) else sh
        val frames = ArrayList<Pair<Long, ByteArray>>()
        if (!caf) {
            // raw frame mode – Toyota style extended addressing at 0x750
            if (tx == 0x750L && bytes[0].u() == 0x40) {
                val pci = bytes[1].u()
                if (pci shr 4 == 3) { pendingExtFrames.forEach { frames += 0x758L to it }; pendingExtFrames = emptyList() }
                else if (bytes.size > 3 && bytes[2].u() == 0x3E) frames += 0x758L to pad(byteArrayOf(0x40, 0x02, 0x7E, 0x00))
                else if (bytes.size > 4 && bytes[2].u() == 0x19) {
                    val resp = byteArrayOf(0x59, 0x02, 0xFF.toByte(), 0x92.toByte(), 0x31, 0x11, 0x09, 0xA0.toByte(), 0x00, 0x13, 0x08)
                    frames += 0x758L to pad(byteArrayOf(0x40, 0x10, resp.size.toByte()) + resp.copyOfRange(0, 5))
                    pendingExtFrames = listOf(
                        pad(byteArrayOf(0x40, 0x21) + resp.copyOfRange(5, 11)),
                    )
                }
            }
            return render(frames, is29)
        }
        val functional = !is29 && tx == 0x7DFL
        val payload = bytes
        if (functional) {
            for ((ecu, resp) in obd(payload)) frames += isotp(ecu, resp)
        } else {
            val (rx, resp) = physical(tx, payload) ?: return listOf("NO DATA")
            if (resp.isNotEmpty()) frames += isotp(rx, resp)
        }
        if (frames.isEmpty()) return listOf("NO DATA")
        return render(frames, is29)
    }

    private fun accept(id: Long, is29: Boolean): Boolean = when (filterMode) {
        "CRA" -> id == cra
        "MASK" -> (id and cm) == (cf and cm)
        else -> if (is29) (id and 0xFFFF00) == 0xDAF100L else if (sh == 0x7DFL) id in 0x7E8..0x7EF else true
    }

    private fun render(frames: List<Pair<Long, ByteArray>>, is29: Boolean): List<String> {
        val vis = frames.filter { accept(it.first, is29) }
        if (vis.isEmpty()) return listOf("NO DATA")
        val sep = if (spaces) " " else ""
        return vis.map { (id, d) ->
            val idS = if (is29) "%08X".format(id).chunked(2).joinToString(sep) else "%03X".format(id)
            (if (headers) idS + sep else "") + d.hex(sep)
        }
    }

    private fun pad(b: ByteArray) = b + ByteArray(8 - b.size) { 0x55 }

    private fun isotp(id: Long, p: ByteArray): List<Pair<Long, ByteArray>> {
        if (p.size <= 7) return listOf(id to pad(byteArrayOf(p.size.toByte()) + p))
        val out = ArrayList<Pair<Long, ByteArray>>()
        out += id to (byteArrayOf((0x10 or (p.size shr 8)).toByte(), p.size.toByte()) + p.copyOfRange(0, 6))
        var off = 6; var seq = 1
        while (off < p.size) { val n = minOf(7, p.size - off); out += id to pad(byteArrayOf((0x20 or (seq and 0xF)).toByte()) + p.copyOfRange(off, off + n)); off += n; seq++ }
        return out
    }

    private fun obd(p: ByteArray): List<Pair<Long, ByteArray>> {
        val h = p.hex("")
        return when {
            h == "0100" -> listOf(0x7E8L to Hex.parse("4100BE3FA813"), 0x7E9L to Hex.parse("410098180001"))
            h == "0120" -> listOf(0x7E8L to Hex.parse("412080000001"))
            h == "0140" -> listOf(0x7E8L to Hex.parse("414040000000"))
            h == "0101" -> listOf(0x7E8L to Hex.parse(if (cleared) "410100076504" else "410182076504"), 0x7E9L to Hex.parse("410100000000"))
            h == "03" -> listOf(0x7E8L to Hex.parse(if (cleared) "4300" else "430203010420"), 0x7E9L to Hex.parse("4300"))
            h == "07" -> listOf(0x7E8L to Hex.parse("4701017100"), 0x7E9L to Hex.parse("4700"))
            h == "0A" -> listOf(0x7E8L to Hex.parse("4A00"))
            h == "04" -> { cleared = true; listOf(0x7E8L to Hex.parse("44"), 0x7E9L to Hex.parse("44")) }
            h == "0902" -> listOf(0x7E8L to (Hex.parse("490201") + vin.toByteArray()))
            h == "090A" -> listOf(0x7E8L to (Hex.parse("490A01") + "ECM-EngineControl\u0000\u0000".toByteArray()))
            h.startsWith("01") -> {
                val sb = StringBuilder("41")
                for (pid in p.drop(1)) when (pid.u()) {
                    0x0C -> sb.append("0C1AF8"); 0x0D -> sb.append("0D32"); 0x05 -> sb.append("057B"); 0x42 -> sb.append("42385C")
                    0x10 -> sb.append("1001F4")
                }
                if (sb.length == 2) emptyList() else listOf(0x7E8L to Hex.parse(sb.toString()))
            }
            h == "020200" -> listOf(0x7E8L to Hex.parse("4202000301"))
            h.startsWith("02") && h.endsWith("00") -> when (p[1].u()) {
                0x0C -> listOf(0x7E8L to Hex.parse("420C000BB8")); 0x05 -> listOf(0x7E8L to Hex.parse("42050090")); else -> emptyList()
            }
            else -> emptyList()
        }
    }

    private var absPendingOnce = true

    private fun physical(tx: Long, p: ByteArray): Pair<Long, ByteArray>? {
        val h = p.hex("")
        val (rx, kind) = when (tx) {
            0x7E0L -> 0x7E8L to "pcm"; 0x7E1L -> 0x7E9L to "tcm"; 0x760L -> 0x768L to "abs"; 0x726L -> 0x72EL to "bcm"
            0x713L -> 0x77DL to "kwp"; 0x18DA28F1L -> 0x18DAF128L to "honda"
            else -> return null
        }
        val r: String = when {
            h == "3E00" -> if (kind == "kwp") "7F3E12" else "7E00"
            h == "22F197" -> when (kind) { "pcm" -> "62F197" + "ENGINE CTRL".toByteArray().hex(""); "abs" -> "62F197" + "ABS".toByteArray().hex(""); else -> "7F2231" }
            h == "22F187" -> if (kind == "pcm") "62F187" + "DL3A-12A650-ARB".toByteArray().hex("") else "7F2231"
            h == "22F189" -> "7F2231"
            h == "22F190" -> if (kind == "pcm") "62F190" + vin.toByteArray().hex("") else "7F2231"
            h == "1902FF" -> when (kind) {
                "pcm" -> if (cleared) "5902FF" else "5902FF0301002F0420002F"
                "abs" -> if (cleared) "5902FF" else "5902FF5210000952110050"   // C1210-00 (failing), C1211 has no failure bits
                "bcm" -> "5902FF9A1311" + "08"
                "honda" -> "5902FF" + "D1000008"
                "kwp" -> "7F1911"
                else -> "5902FF"
            }
            h == "1802FF00" && kind == "kwp" -> "5801" + "0123E0"
            h.startsWith("14") -> when (kind) {
                "bcm" -> "7F1433"
                "abs" -> if (absPendingOnce) { absPendingOnce = false; "7F1478" } else { cleared = true; "54" }
                "kwp" -> "54"
                else -> "54"
            }
            h == "1003" -> "500300320190"
            h == "1001" -> "500100320190"
            else -> "7F" + h.take(2) + "11"
        }
        return rx to Hex.parse(r)
    }

    private fun at(a: String): List<String> {
        when {
            a == "Z" -> { echo = true; headers = false; spaces = true; caf = true; proto = 0; sh = 0x7DF; filterMode = "AUTO"; return listOf("", "ELM327 v1.5") }
            a == "WS" -> return listOf("ELM327 v1.5")
            a == "I" -> return listOf("ELM327 v1.5")
            a == "@1" -> return listOf("OBDII to RS232 Interpreter")
            a == "RV" -> return listOf("12.6V")
            a == "E0" -> echo = false; a == "E1" -> echo = true
            a == "H1" -> headers = true; a == "H0" -> headers = false
            a == "S1" -> spaces = true; a == "S0" -> spaces = false
            a == "CAF1" -> caf = true; a == "CAF0" -> caf = false
            a.startsWith("SP") -> proto = a.substring(2).toInt(16)
            a == "DPN" -> return listOf(if (proto == 0) "A6" else proto.toString(16).uppercase())
            a.startsWith("SH") -> { val v = a.substring(2); sh = v.toLong(16) }
            a.startsWith("CP") -> cp = a.substring(2).toInt(16)
            a.startsWith("CRA") -> { if (clone) return listOf("?"); filterMode = "CRA"; cra = a.substring(3).toLong(16) }
            a == "AR" -> filterMode = "AUTO"
            a.startsWith("CF") -> { cf = a.substring(2).toLong(16); filterMode = "MASK" }
            a.startsWith("CM") -> { cm = a.substring(2).toLong(16); filterMode = "MASK" }
            a.startsWith("R") && a.length == 2 -> responses = a[1] == '1'
            a in setOf("L0", "D0", "AT1", "AT0", "ST19", "ST32") || a.startsWith("FC") || a.startsWith("CEA") -> {}
            else -> return listOf("?")
        }
        return listOf("OK")
    }
}
