package com.harborapps.autopsy.core

import java.io.IOException

class ElmException(msg: String) : IOException(msg)

/** One CAN frame or legacy (J1850 / K-line) message as printed by the adapter. */
class Frame(val id: Long, val data: ByteArray)

/** A complete (reassembled) diagnostic message from one ECU. */
class EcuMessage(val ecu: Long, val data: ByteArray) {
    override fun toString() = "%X: %s".format(ecu, data.hex())
}

/** Where a module lives on the bus. rx = the ID the module answers on. */
data class CanAddress(
    val tx: Long,
    val rx: Long,
    val bits29: Boolean = false,
    /** Extended (ISO 15765-2 "extended addressing") target byte, e.g. BMW / Toyota sub-buses. */
    val txExt: Int? = null,
    val rxExt: Int? = null,
) {
    val label: String
        get() = buildString {
            append(tx.hexId(bits29))
            txExt?.let { append("/" + it.hex2()) }
            append(" → ")
            append(rx.hexId(bits29))
        }
}

data class AdapterInfo(
    val version: String,
    val description: String,
    val isStn: Boolean,
    val stnId: String,
    val voltage: String,
    val unsupported: Set<String>,
) {
    /** Heuristic: v2.1 / v1.5 Chinese clones are the ones that most often lie about features. */
    val likelyClone: Boolean
        get() = !isStn && (version.contains("v2.1") || version.contains("v1.5") || version.contains("v2.2"))

    val canMsCan: Boolean get() = isStn || description.contains("vLinker", true)
}

/**
 * Driver for ELM327 and compatibles (STN11xx/21xx OBDLink, vLinker, Vgate, Veepeak,
 * Konnwei and the endless clones). Everything here is blocking + synchronized:
 * an ELM can only do one thing at a time.
 */
class Elm327(val transport: Transport, private val log: (String) -> Unit = {}) {

    companion object {
        val PROTOCOLS = mapOf(
            0 to "Automatic",
            1 to "SAE J1850 PWM (41.6k)",
            2 to "SAE J1850 VPW (10.4k)",
            3 to "ISO 9141-2",
            4 to "ISO 14230-4 KWP (5-baud init)",
            5 to "ISO 14230-4 KWP (fast init)",
            6 to "ISO 15765-4 CAN 11-bit 500k",
            7 to "ISO 15765-4 CAN 29-bit 500k",
            8 to "ISO 15765-4 CAN 11-bit 250k",
            9 to "ISO 15765-4 CAN 29-bit 250k",
            10 to "SAE J1939 CAN 29-bit 250k",
            11 to "User CAN 1",
            12 to "User CAN 2",
        )

        private val ERRORS = listOf(
            "NO DATA", "CAN ERROR", "UNABLE TO CONNECT", "BUS ERROR", "BUS BUSY", "FB ERROR",
            "DATA ERROR", "BUFFER FULL", "STOPPED", "<RX ERROR", "ERR", "BUS INIT ERROR", "ACT ALERT", "LV RESET",
        )
        const val PAD = 0xAA
    }

    var info = AdapterInfo("", "", false, "", "", emptySet()); private set

    /** Protocol the vehicle actually talks (detected), and the one currently selected (may differ while scanning 29-bit IDs). */
    var vehicleProtocol = 0; private set
    var currentProtocol = 0; private set

    val isCan: Boolean get() = currentProtocol in 6..12
    val is29: Boolean get() = currentProtocol == 7 || currentProtocol == 9 || currentProtocol == 10
    val vehicleIsCan: Boolean get() = vehicleProtocol in 6..9

    private val unsupported = HashSet<String>()
    private val atState = HashMap<String, String>()

    // ---------------------------------------------------------------- low level

    /** Send a raw command and return cleaned response lines (no echo, no prompt). */
    @Synchronized
    fun raw(cmd: String, timeoutMs: Long = 2000): List<String> {
        while (transport.read(0) != null) { /* drain stale bytes */ }
        log("> $cmd")
        transport.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs
        var gotPrompt = false
        while (true) {
            val rem = deadline - System.currentTimeMillis()
            if (rem <= 0) break
            val chunk = transport.read(rem) ?: break
            sb.append(String(chunk, Charsets.ISO_8859_1))
            if (sb.indexOf(">") >= 0) { gotPrompt = true; break }
        }
        val compactCmd = cmd.replace(" ", "")
        val lines = sb.toString().replace("\u0000", "").replace(">", "")
            .split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.replace(" ", "") != compactCmd }
            .mapNotNull { line ->
                when {
                    line.startsWith("SEARCHING") -> null
                    line.startsWith("BUS INIT") -> if (line.contains("ERROR")) "BUS INIT ERROR" else line.substringAfter("OK", "").trim().ifEmpty { null }
                    else -> line
                }
            }
        lines.forEach { log("< $it") }
        if (!gotPrompt) {
            log("! no prompt after ${timeoutMs}ms – recovering")
            recover()
            if (lines.isEmpty()) throw ElmException("Adapter did not answer '$cmd'")
        }
        return lines
    }

    /** Abort whatever the adapter is doing and get back to a clean prompt. */
    @Synchronized
    fun recover() {
        try {
            transport.write("X".toByteArray())        // any byte interrupts a busy ELM
            Thread.sleep(250)
            while (transport.read(0) != null) {}
            transport.write("X\r".toByteArray())      // unknown command at an idle prompt → "?" (never a bare CR: that repeats the last command)
            val end = System.currentTimeMillis() + 1000
            val sb = StringBuilder()
            while (System.currentTimeMillis() < end) {
                val c = transport.read(end - System.currentTimeMillis()) ?: break
                sb.append(String(c, Charsets.ISO_8859_1)); if (sb.contains('>')) break
            }
            while (transport.read(0) != null) {}
        } catch (_: Exception) { }
    }

    /** AT/ST command. Returns false if the adapter does not know it ("?"). */
    fun at(cmd: String, timeoutMs: Long = 1500): Boolean {
        val key = cmd.replace(" ", "").uppercase().take(6)
        val r = try { raw(cmd, timeoutMs) } catch (e: ElmException) { return false }
        val ok = r.none { it == "?" || it.contains("ERROR") }
        if (!ok) { unsupported.add(key); log("! adapter does not support $cmd") }
        return ok
    }

    /** Set an AT parameter only if it changed (saves a round trip per request on slow BT links). */
    private fun setAt(name: String, value: String): Boolean {
        if (atState[name] == value) return true
        if (unsupported.contains(("AT$name").take(6))) return false
        val ok = at("AT$name$value")
        if (ok) atState[name] = value else atState.remove(name)
        return ok
    }

    private fun forgetCanState() {
        listOf("SH", "CP", "CRA", "FCSH", "FCSD", "FCSM", "CF", "CM", "CEA").forEach { atState.remove(it) }
    }

    fun supports(atCmd: String) = !unsupported.contains(atCmd.replace(" ", "").uppercase().take(6))

    // ---------------------------------------------------------------- setup

    @Synchronized
    fun initialize(): AdapterInfo {
        recover()
        var z = runCatching { raw("ATZ", 4000) }.getOrDefault(emptyList())
        if (z.none { it.contains("ELM", true) || it.contains("STN", true) || it.contains("OBD", true) }) {
            z = runCatching { raw("ATWS", 3000) }.getOrDefault(emptyList()) // warm start – some clones choke on ATZ
        }
        atState.clear()
        at("ATE0"); at("ATL0"); at("ATS1"); at("ATH1")
        at("ATD0")
        at("ATAT1")
        at("ATCAF1"); atState["CAF"] = "1"
        atState["R"] = "1"
        val version = raw("ATI").lastOrNull { it.isNotBlank() && it != "OK" } ?: z.lastOrNull().orEmpty()
        val desc = runCatching { raw("AT@1").firstOrNull().orEmpty() }.getOrDefault("").let { if (it == "?") "" else it }
        val sti = runCatching { raw("STI").firstOrNull().orEmpty() }.getOrDefault("")
        val isStn = sti.startsWith("STN", true) || sti.contains("OBDLink", true)
        val volts = runCatching { raw("ATRV").firstOrNull().orEmpty() }.getOrDefault("")
        info = AdapterInfo(version, desc, isStn, if (isStn) sti else "", volts, unsupported.toSet())
        log("Adapter: $version ${if (isStn) "($sti)" else ""} $desc  battery $volts")
        return info
    }

    /** Find the vehicle protocol. Tries automatic search, then each protocol explicitly (helps clones). */
    @Synchronized
    fun connectVehicle(preferred: Int? = null): Boolean {
        val attempts = buildList {
            if (preferred != null && preferred != 0) add(preferred)
            add(0); addAll(listOf(6, 8, 7, 9, 2, 1, 3, 5, 4))
        }.distinct()
        for (p in attempts) {
            setProtocol(p)
            val timeout = if (p == 0) 20_000L else if (p in 3..5) 9_000L else 6_000L
            val msgs = try { requestObd("0100", timeout) } catch (e: ElmException) { emptyList() }
            if (msgs.any { it.data.size >= 2 && it.data[0].u() == 0x41 && it.data[1].u() == 0x00 }) {
                val dpn = raw("ATDPN").firstOrNull().orEmpty().trim().removePrefix("A")
                val n = dpn.toIntOrNull(16) ?: p
                vehicleProtocol = n; currentProtocol = n
                if (p == 0) setProtocol(n) // lock it in: faster, and no surprise re-search mid-scan
                vehicleProtocol = n
                log("Vehicle protocol: ${PROTOCOLS[n]}")
                return true
            }
        }
        return false
    }

    fun setProtocol(p: Int) {
        at("ATSP" + p.toString(16).uppercase())
        currentProtocol = p
        forgetCanState()
    }

    fun batteryVoltage(): String = runCatching { raw("ATRV").firstOrNull().orEmpty() }.getOrDefault("")

    // ---------------------------------------------------------------- generic OBD (functional broadcast)

    /** Request on the default OBD functional address; returns one message per responding ECU. */
    @Synchronized
    fun requestObd(hex: String, timeoutMs: Long = 4000): List<EcuMessage> {
        if (isCan && vehicleProtocol != 0 && currentProtocol != vehicleProtocol) setProtocol(vehicleProtocol)
        if (isCan) {
            if (is29) { setAt("CP", "18"); setAt("SH", "DB33F1") } else setAt("SH", "7DF")
            if (atState["CRA"] != "AUTO") { if (at("ATAR")) atState["CRA"] = "AUTO" }
            setAt("FCSM", "0")
        }
        val lines = raw(hex, timeoutMs)
        checkErrors(lines, allowNoData = true)
        return reassemble(parseFrames(lines), ext = false)
    }

    private fun checkErrors(lines: List<String>, allowNoData: Boolean) {
        val err = lines.firstOrNull { l -> ERRORS.any { l.startsWith(it) } || l == "?" } ?: return
        if (allowNoData && err.startsWith("NO DATA")) return
        if (lines.any { Hex.isHex(it.replace(" ", "")) }) return // partial data is still data
        throw ElmException(err)
    }

    // ---------------------------------------------------------------- physical addressing (modules)

    /** Point the adapter at one module: header, receive filter, flow control. */
    @Synchronized
    fun select(addr: CanAddress) {
        if (!vehicleIsCan) throw ElmException("Module addressing needs a CAN vehicle")
        val want = when {
            addr.bits29 && vehicleProtocol == 6 -> 7
            addr.bits29 && vehicleProtocol == 8 -> 9
            !addr.bits29 && vehicleProtocol == 7 -> 6
            !addr.bits29 && vehicleProtocol == 9 -> 8
            else -> vehicleProtocol
        }
        if (currentProtocol != want) setProtocol(want)
        if (addr.bits29) {
            setAt("CP", ((addr.tx shr 24) and 0x1F).toInt().hex2())
            setAt("SH", "%06X".format(addr.tx and 0xFFFFFF))
            setAt("CRA", "%08X".format(addr.rx))
            setAt("FCSH", "%08X".format(addr.tx))
        } else {
            setAt("SH", "%03X".format(addr.tx))
            setAt("CRA", "%03X".format(addr.rx))
            setAt("FCSH", "%03X".format(addr.tx))
        }
        setAt("FCSD", if (addr.txExt != null) addr.txExt.hex2() + "300000" else "300000")
        setAt("FCSM", "1")
    }

    /**
     * Send a diagnostic request to one module and return what it answered.
     * Uses the adapter's own ISO-TP for normal addressing and short requests,
     * and a manual ISO-TP implementation for extended addressing or long (multi-frame) requests.
     */
    @Synchronized
    fun request(addr: CanAddress, payload: ByteArray, timeoutMs: Long = 3000): List<EcuMessage> {
        if (addr.txExt != null || addr.rxExt != null || payload.size > 7) return manualIsoTp(addr, payload, timeoutMs)
        select(addr)
        val lines = raw(payload.hex(""), timeoutMs)
        checkErrors(lines, allowNoData = true)
        return reassemble(parseFrames(lines).filter { it.id == addr.rx }, ext = false)
    }

    /** ISO-TP done by hand with ATCAF0: works on any ELM, needed for extended addressing and long writes. */
    private fun manualIsoTp(addr: CanAddress, payload: ByteArray, timeoutMs: Long): List<EcuMessage> {
        select(addr)
        val pre = addr.txExt?.let { byteArrayOf(it.toByte()) } ?: ByteArray(0)
        val room = 8 - pre.size
        fun frame(vararg parts: ByteArray): String {
            val b = parts.fold(pre) { acc, p -> acc + p }
            return (b + ByteArray(8 - b.size) { PAD.toByte() }).hex("")
        }
        setAt("CAF", "0")
        try {
            val frames = ArrayList<Frame>()
            if (payload.size <= room - 1) {
                setAt("R", "1")
                frames += parseFrames(raw(frame(byteArrayOf(payload.size.toByte()), payload), timeoutMs))
            } else {
                // First frame
                val len = payload.size
                val firstChunk = room - 2
                val ff = frame(byteArrayOf((0x10 or (len shr 8)).toByte(), (len and 0xFF).toByte()), payload.copyOfRange(0, firstChunk))
                val fcLines = raw(ff, timeoutMs)
                val fc = parseFrames(fcLines).firstOrNull { it.id == addr.rx && stripExt(it, addr).let { d -> d.isNotEmpty() && d[0].u() shr 4 == 3 } }
                    ?: throw ElmException("Module did not send flow control")
                val fcd = stripExt(fc, addr)
                if (fcd[0].u() and 0x0F == 2) throw ElmException("Module aborted transfer (overflow)")
                val bs = fcd.getOrNull(1)?.u() ?: 0
                val stMin = (fcd.getOrNull(2)?.u() ?: 0).let { if (it <= 0x7F) it.toLong() else 1L }
                var off = firstChunk; var seq = 1; var sinceFc = 0
                while (off < len) {
                    val n = minOf(room - 1, len - off)
                    val cf = frame(byteArrayOf((0x20 or (seq and 0x0F)).toByte()), payload.copyOfRange(off, off + n))
                    off += n; seq++; sinceFc++
                    val last = off >= len
                    val needFc = bs != 0 && sinceFc == bs && !last
                    if (last || needFc) {
                        setAt("R", "1")
                        val l = raw(cf, timeoutMs)
                        if (needFc) { sinceFc = 0 } else frames += parseFrames(l)
                    } else {
                        setAt("R", "0")
                        raw(cf, 500)
                        if (stMin > 0) Thread.sleep(stMin)
                    }
                }
            }
            // If the module answered with a First Frame, we owe it a Flow Control before it sends the rest.
            val mine = frames.filter { it.id == addr.rx }.toMutableList()
            val first = mine.map { stripExt(it, addr) }.firstOrNull { it.isNotEmpty() && it[0].u() shr 4 == 1 }
            if (first != null) {
                val total = ((first[0].u() and 0x0F) shl 8) or first[1].u()
                val have = first.size - 2 + mine.map { stripExt(it, addr) }.filter { it.isNotEmpty() && it[0].u() shr 4 == 2 }.sumOf { it.size - 1 }
                if (have < total) {
                    setAt("R", "1")
                    mine += parseFrames(raw(frame(byteArrayOf(0x30, 0x00, 0x00)), timeoutMs)).filter { it.id == addr.rx }
                }
            }
            return reassemble(mine, ext = addr.rxExt != null)
        } finally {
            setAt("CAF", "1"); setAt("R", "1")
        }
    }

    private fun stripExt(f: Frame, addr: CanAddress): ByteArray =
        if (addr.rxExt != null && f.data.isNotEmpty()) f.data.copyOfRange(1, f.data.size) else f.data

    /**
     * Probe one transmit ID with TesterPresent and report who answered (any ID inside [filterId]/[mask]).
     * Answering negatively still proves a module is there.
     */
    @Synchronized
    fun probe(tx: Long, bits29: Boolean, filterId: Long, mask: Long, txExt: Int? = null): List<CanAddress> {
        val want = when {
            bits29 && vehicleProtocol == 6 -> 7; bits29 && vehicleProtocol == 8 -> 9
            !bits29 && vehicleProtocol == 7 -> 6; !bits29 && vehicleProtocol == 9 -> 8
            else -> vehicleProtocol
        }
        if (currentProtocol != want) setProtocol(want)
        if (bits29) { setAt("CP", ((tx shr 24) and 0x1F).toInt().hex2()); setAt("SH", "%06X".format(tx and 0xFFFFFF)) }
        else setAt("SH", "%03X".format(tx))
        val f = if (bits29) "%08X".format(filterId) else "%03X".format(filterId)
        val m = if (bits29) "%08X".format(mask) else "%03X".format(mask)
        if (atState["CF"] != f || atState["CM"] != m || atState["CRA"] != "MASK") {
            at("ATCF$f"); at("ATCM$m"); atState["CF"] = f; atState["CM"] = m; atState["CRA"] = "MASK"
        }
        val lines = if (txExt != null) {
            setAt("CAF", "0")
            try { raw(byteArrayOf(txExt.toByte(), 0x02, 0x3E, 0x00, PAD.toByte(), PAD.toByte(), PAD.toByte(), PAD.toByte()).hex(""), 1500) }
            finally { setAt("CAF", "1") }
        } else raw("3E00", 1500)
        return parseFrames(lines).filter { it.id != tx }.mapNotNull { fr ->
            val d = if (txExt != null) fr.data.drop(1).toByteArray() else fr.data
            if (d.size < 3) return@mapNotNull null
            val pci = d[0].u()
            val ok = (pci == 0x02 && d[1].u() == 0x7E) || (pci == 0x03 && d[1].u() == 0x7F && d[2].u() == 0x3E)
            if (!ok) null else CanAddress(tx, fr.id, bits29, txExt, if (txExt != null) fr.data[0].u() else null)
        }.distinct()
    }

    /** Fast, short-timeout mode for sweeping hundreds of addresses. */
    fun sweepTiming(on: Boolean) {
        if (on) { at("ATAT0"); at("ATST19") } // ~100 ms per silent address
        else { at("ATAT1"); at("ATST32") }
    }

    fun resetFilters() {
        if (at("ATAR")) atState["CRA"] = "AUTO"
        atState.remove("CF"); atState.remove("CM")
    }

    // ---------------------------------------------------------------- parsing

    fun parseFrames(lines: List<String>): List<Frame> {
        val out = ArrayList<Frame>()
        for (line in lines) {
            val s = line.replace(" ", "")
            if (!Hex.isHex(s)) continue
            if (isCan) {
                val idLen = if (is29) 8 else 3
                if (s.length < idLen + 2 || (s.length - idLen) % 2 != 0) continue
                out += Frame(s.substring(0, idLen).toLong(16), Hex.parse(s.substring(idLen)))
            } else {
                if (s.length % 2 != 0) continue
                val b = Hex.parse(s)
                if (b.size < 5) continue
                val hdr = if ((currentProtocol == 4 || currentProtocol == 5) && (b[0].u() and 0x3F) == 0) 4 else 3
                if (b.size <= hdr + 1) continue
                out += Frame(b[2].u().toLong(), b.copyOfRange(hdr, b.size - 1)) // drop checksum
            }
        }
        return out
    }

    /** ISO 15765-2 reassembly of frames as printed with headers on. Legacy messages pass straight through. */
    fun reassemble(frames: List<Frame>, ext: Boolean): List<EcuMessage> {
        if (!isCan) return frames.map { EcuMessage(it.id, it.data) }
        val out = ArrayList<EcuMessage>()
        class Pending(val total: Int) { val buf = java.io.ByteArrayOutputStream() }
        val pending = LinkedHashMap<Long, Pending>()
        for (f in frames) {
            val d = if (ext && f.data.isNotEmpty()) f.data.copyOfRange(1, f.data.size) else f.data
            if (d.isEmpty()) continue
            when (d[0].u() shr 4) {
                0 -> {
                    var len = d[0].u() and 0x0F; var off = 1
                    if (len == 0 && d.size > 1) { len = d[1].u(); off = 2 }
                    out += EcuMessage(f.id, d.copyOfRange(off, minOf(off + len, d.size)))
                }
                1 -> {
                    if (d.size < 2) continue
                    val total = ((d[0].u() and 0x0F) shl 8) or d[1].u()
                    pending[f.id] = Pending(total).also { it.buf.write(d, 2, d.size - 2) }
                }
                2 -> {
                    val p = pending[f.id] ?: continue
                    p.buf.write(d, 1, d.size - 1)
                    if (p.buf.size() >= p.total) {
                        out += EcuMessage(f.id, p.buf.toByteArray().copyOf(p.total)); pending.remove(f.id)
                    }
                }
                else -> {}
            }
        }
        pending.forEach { (id, p) -> out += EcuMessage(id, p.buf.toByteArray()) } // truncated – better than nothing
        return out
    }

    // ---------------------------------------------------------------- adapter-specific buses

    /**
     * Ford MS-CAN (pins 3/11) and GM single-wire CAN (pin 1) need an adapter with the extra
     * transceivers: OBDLink MX/MX+/EX (STN) or vLinker FS/MC. Returns false if not possible.
     */
    @Synchronized
    fun switchBus(bus: Bus): Boolean {
        val ok = when (bus) {
            Bus.HS_CAN -> { if (info.isStn) at("STP33"); true }
            Bus.MS_CAN -> info.isStn && at("STP53")
            Bus.SW_CAN -> info.isStn && at("STP63")
        }
        if (ok && bus == Bus.HS_CAN && vehicleProtocol != 0) setProtocol(vehicleProtocol)
        if (ok && bus != Bus.HS_CAN) { currentProtocol = 6; forgetCanState() } // treat as 11-bit CAN for parsing
        return ok
    }

    enum class Bus { HS_CAN, MS_CAN, SW_CAN }
}
