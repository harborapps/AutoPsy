package com.harborapps.autopsy.core

class UdsResponse(val data: ByteArray?, val nrc: Int?, val silent: Boolean = false, /** Why the request failed, if it was more than plain silence. */ val error: String? = null) {
    val ok get() = data != null
    val nrcText: String? get() = nrc?.let { Uds.nrcName(it) }
    override fun toString() = when {
        data != null -> data.hex()
        nrc != null -> "NRC ${nrc.hex2()} ${Uds.nrcName(nrc)}"
        else -> error ?: "no response"
    }
}

/** ISO 14229 (UDS) + ISO 14230 (KWP2000-on-CAN) client on top of the ELM driver. */
class Uds(private val elm: Elm327) {

    fun request(addr: CanAddress, payload: ByteArray, timeoutMs: Long = 3000): UdsResponse {
        val sid = payload[0].u()
        repeat(6) {
            val msgs = try { elm.request(addr, payload, timeoutMs) } catch (e: ElmException) { return UdsResponse(null, null, silent = true, error = e.message) }
            val pos = msgs.lastOrNull { it.data.isNotEmpty() && it.data[0].u() == sid + 0x40 }
            if (pos != null) return UdsResponse(pos.data, null)
            val neg = msgs.lastOrNull { it.data.size >= 3 && it.data[0].u() == 0x7F && it.data[1].u() == sid }
                ?: return UdsResponse(null, null, silent = true)
            val nrc = neg.data[2].u()
            if (nrc != 0x78 && nrc != 0x21) return UdsResponse(null, nrc)
            Thread.sleep(if (nrc == 0x78) 1200 else 300) // response pending / busy: ask again
        }
        return UdsResponse(null, 0x78)
    }

    fun session(addr: CanAddress, type: Int) = request(addr, byteArrayOf(0x10, type.toByte()))

    fun readDid(addr: CanAddress, did: Int): ByteArray? {
        val r = request(addr, byteArrayOf(0x22, (did shr 8).toByte(), did.toByte()))
        return r.data?.takeIf { it.size > 3 }?.copyOfRange(3, r.data.size)
    }

    fun readDidText(addr: CanAddress, did: Int): String? = readDid(addr, did)?.let { ascii(it) }?.takeIf { it.length >= 2 }

    /** Read DTCs: UDS 19 02, falling back to KWP2000 18 02 and to the extended session if the module insists. */
    fun readDtcs(addr: CanAddress): Pair<String, Result<List<Dtc>>> {
        var r = request(addr, byteArrayOf(0x19, 0x02, 0xFF.toByte()), 4000)
        if (!r.ok && (r.nrc == 0x7F || r.nrc == 0x22 || r.nrc == 0x7E)) {
            session(addr, 0x03); r = request(addr, byteArrayOf(0x19, 0x02, 0xFF.toByte()), 4000)
        }
        if (r.ok) return "UDS" to Result.success(parseUds19(r.data!!))
        if (r.error != null) return "?" to Result.failure(ElmException(r.error)) // unreadable, not "speaks another protocol"
        if (r.nrc == 0x11 || r.nrc == 0x31 || r.nrc == 0x12 || r.silent) {
            val k = request(addr, byteArrayOf(0x18, 0x02, 0xFF.toByte(), 0x00), 4000)
            if (k.ok) return "KWP2000" to Result.success(parseKwp18(k.data!!))
            if (r.silent && k.silent) return "?" to Result.failure(ElmException(k.error ?: "No response"))
        }
        return "UDS" to Result.failure(ElmException(r.toString()))
    }

    fun clearDtcs(addr: CanAddress, protocol: String): UdsResponse {
        val req = if (protocol == "KWP2000") byteArrayOf(0x14, 0xFF.toByte(), 0x00) else byteArrayOf(0x14, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        var r = request(addr, req, 6000)
        if (!r.ok && (r.nrc == 0x7F || r.nrc == 0x22 || r.nrc == 0x7E)) {
            session(addr, 0x03); r = request(addr, req, 6000)
            request(addr, byteArrayOf(0x10, 0x01))
        }
        return r
    }

    companion object {
        fun ascii(b: ByteArray) = String(b.map { it.u() }.filter { it in 0x20..0x7E }.map { it.toChar() }.toCharArray()).trim()

        fun parseUds19(d: ByteArray): List<Dtc> {
            // 59 02 <availabilityMask> [DTC_hi DTC_mid DTC_lo status]...
            val out = ArrayList<Dtc>()
            var i = 3
            while (i + 3 < d.size) {
                val a = d[i].u(); val b = d[i + 1].u(); val ftb = d[i + 2].u(); val st = d[i + 3].u()
                // Skip records with no failure-ish bits set (e.g. only "test not completed").
                if ((a or b or ftb) != 0 && (st and 0xAF) != 0) out += Dtc(Dtc.decode(a, b), DtcKind.MODULE, ftb, st)
                i += 4
            }
            return out
        }

        fun parseKwp18(d: ByteArray): List<Dtc> {
            // 58 <count> [DTC_hi DTC_lo status]...
            val out = ArrayList<Dtc>()
            var i = 2
            while (i + 2 <= d.size - 1) {
                val a = d[i].u(); val b = d[i + 1].u(); val st = d[i + 2].u()
                if (a or b != 0) out += Dtc(Dtc.decode(a, b), DtcKind.MODULE, null, null)
                i += 3
            }
            return out
        }

        fun nrcName(n: Int) = when (n) {
            0x10 -> "general reject"; 0x11 -> "service not supported"; 0x12 -> "sub-function not supported"
            0x13 -> "incorrect message length"; 0x14 -> "response too long"; 0x21 -> "busy – repeat request"
            0x22 -> "conditions not correct (try key on, engine off)"; 0x24 -> "request sequence error"
            0x31 -> "request out of range"; 0x33 -> "security access denied (locked / secure gateway)"
            0x35 -> "invalid key"; 0x36 -> "exceeded number of attempts"; 0x37 -> "required time delay not expired"
            0x70 -> "upload/download not accepted"; 0x72 -> "general programming failure"; 0x78 -> "response pending (timed out)"
            0x7E -> "sub-function not supported in active session"; 0x7F -> "service not supported in active session"
            0x81 -> "RPM too high"; 0x83 -> "engine is running"; 0x88 -> "vehicle speed too high"; 0x92, 0x93 -> "voltage out of range"
            else -> "error 0x" + n.hex2()
        }
    }
}
