package com.harborapps.autopsy.core

enum class ReadState {
    /** The car answered; an empty list really means no codes. */
    READ,
    /** The car talks to us but doesn't answer this request (normal for services it doesn't have). */
    NOT_REPORTED,
    /** We don't know: error, silence or a garbled answer. Never show this as "no codes". */
    FAILED,
}

/** Codes of one kind per ECU, and whether they can be trusted. */
class CodeRead(val codes: Map<Long, List<Dtc>>, val state: ReadState, val detail: String? = null) {
    val count get() = codes.values.sumOf { it.size }
}

/** [code] is null when the car says nothing is stored (only meaningful if [state] is READ). */
class FreezeFrame(val state: ReadState, val code: String? = null, val values: Map<Int, Double> = emptyMap(), val detail: String? = null)

/** What each ECU said to a Mode 04 clear. */
class ClearOutcome(val cleared: Set<Long>, val refused: Map<Long, String>, val silent: Set<Long>) {
    val complete get() = cleared.isNotEmpty() && refused.isEmpty() && silent.isEmpty()
}

/** Legislated OBD-II services (SAE J1979) – these work on every 1996+ car sold in the US. */
class Obd(private val elm: Elm327) {

    var supported: Set<Int> = emptySet(); private set
    /** ECUs that answered the basic "what do you support" request, so we know who should answer a clear. */
    var ecus: Set<Long> = emptySet(); private set

    fun loadSupportedPids(): Set<Int> {
        val all = HashSet<Int>()
        var base = 0
        while (base <= 0xC0) {
            val msgs = elm.requestObd("01" + base.hex2(), 4000)
            val bits = msgs.filter { it.data.size >= 6 && it.data[0].u() == 0x41 && it.data[1].u() == base }
            if (bits.isEmpty()) break
            if (base == 0) ecus = bits.map { it.ecu }.toSet()
            bits.forEach { all += Pids.parseSupport(base, it.data.copyOfRange(2, 6)) }
            if (!all.contains(base + 0x20)) break
            base += 0x20
        }
        supported = all
        return all
    }

    fun monitorStatus(): MonitorStatus? {
        val msgs = elm.requestObd("0101")
        // Combine: MIL on if any ECU says so; monitors from the engine ECU (lowest ID).
        val parsed = msgs.filter { it.data.size >= 6 && it.data[0].u() == 0x41 && it.data[1].u() == 0x01 }
            .sortedBy { it.ecu }.mapNotNull { MonitorStatus.parse(it.data.copyOfRange(2, 6)) }
        val first = parsed.firstOrNull() ?: return null
        return first.copy(milOn = parsed.any { it.milOn }, dtcCount = parsed.sumOf { it.dtcCount })
    }

    /**
     * Mode 03 (stored), 07 (pending), 0A (permanent). Errors come back as FAILED and silence as NOT_REPORTED
     * (see [Scanner.readGeneric] for how silence is judged); a lost adapter link throws.
     */
    fun readCodes(kind: DtcKind): CodeRead {
        val mode = when (kind) { DtcKind.STORED -> 0x03; DtcKind.PENDING -> 0x07; DtcKind.PERMANENT -> 0x0A; else -> 0x03 }
        val msgs = try { elm.requestObd(mode.hex2(), 6000, strict = true) }
                   catch (e: ElmException) { return CodeRead(emptyMap(), ReadState.FAILED, e.message) }
        val out = LinkedHashMap<Long, MutableList<Dtc>>()
        for (m in msgs) {
            val d = m.data
            if (d.isEmpty() || d[0].u() != mode + 0x40) continue
            val start = if (elm.isCan) 2 else 1
            var i = start
            while (i + 1 < d.size) {
                val a = d[i].u(); val b = d[i + 1].u()
                if (a != 0 || b != 0) out.getOrPut(m.ecu) { mutableListOf() } += Dtc(Dtc.decode(a, b), kind)
                i += 2
            }
            out.getOrPut(m.ecu) { mutableListOf() }
        }
        if (out.isEmpty()) return CodeRead(emptyMap(), ReadState.NOT_REPORTED)
        return CodeRead(out.mapValues { it.value.distinctBy { d -> d.code } }, ReadState.READ)
    }

    /** Mode 04. Clears emissions codes and freeze frames in every OBD ECU (resets readiness monitors!). */
    fun clearCodes(): ClearOutcome {
        val msgs = elm.requestObd("04", 10_000)
        val cleared = msgs.filter { it.data.isNotEmpty() && it.data[0].u() == 0x44 }.map { it.ecu }.toSet()
        val refused = msgs.filter { it.ecu !in cleared && it.data.size >= 3 && it.data[0].u() == 0x7F && it.data[1].u() == 0x04 }
            .associate { it.ecu to Uds.nrcName(it.data[2].u()) }
        return ClearOutcome(cleared, refused, ecus - cleared - refused.keys)
    }

    fun vin(): String? = Vin.fromMode09(elm.requestObd("0902", 6000).filter { it.data.size > 3 && it.data[0].u() == 0x49 && it.data[1].u() == 0x02 })

    /** Mode 09 PID 0A – ECU names, where supported. */
    fun ecuNames(): Map<Long, String> = orNull {
        elm.requestObd("090A", 4000).filter { it.data.size > 3 && it.data[0].u() == 0x49 && it.data[1].u() == 0x0A }
            .associate { it.ecu to Uds.ascii(it.data.copyOfRange(3, it.data.size)).replace(Regex("\\s+"), " ") }
    } ?: emptyMap()

    /** Values that didn't arrive are missing from the result, so an empty map means the car isn't answering. Reads several PIDs at once (CAN allows six per request; legacy protocols one at a time). */
    fun read(pids: List<Pid>): Map<Int, Double> {
        val out = HashMap<Int, Double>()
        val batch = if (elm.isCan) 6 else 1
        for (group in pids.chunked(batch)) {
            val msgs = try { elm.requestObd("01" + group.joinToString("") { it.id.hex2() }, 2500) } catch (e: ElmException) { continue }
            for (m in msgs.sortedBy { it.ecu }) parseMode01(m.data, out)
            // Some clones/ECUs mishandle multi-PID requests: retry singly for anything missing.
            if (group.size > 1) group.filter { it.id !in out }.forEach { p ->
                try { elm.requestObd("01" + p.id.hex2(), 2000).sortedBy { it.ecu }.forEach { parseMode01(it.data, out) } } catch (_: ElmException) { }
            }
        }
        return out
    }

    private fun parseMode01(d: ByteArray, out: MutableMap<Int, Double>) {
        if (d.isEmpty() || (d[0].u() != 0x41 && d[0].u() != 0x42)) return
        var i = 1
        while (i < d.size) {
            val pid = Pids.byId[d[i].u()] ?: return
            if (d[0].u() == 0x42) i++ // freeze frame number byte follows the PID
            val start = i + 1
            if (start + pid.bytes > d.size) return
            if (pid.id !in out) out[pid.id] = pid.decode(IntArray(pid.bytes) { d[start + it].u() })
            i = start + pid.bytes
        }
    }

    /** Mode 02 freeze frame 0: the code that triggered it plus a snapshot of the main PIDs. */
    fun freezeFrame(): FreezeFrame {
        val answers = try { elm.requestObd("020200", strict = true) }
                      catch (e: ElmException) { return FreezeFrame(ReadState.FAILED, detail = e.message) }
        val codes = answers.filter { it.data.size >= 5 && it.data[0].u() == 0x42 }.map { Dtc.decode(it.data[3].u(), it.data[4].u()) }
        if (codes.isEmpty()) return FreezeFrame(ReadState.NOT_REPORTED)
        val trig = codes.firstOrNull { it != "P0000" } ?: return FreezeFrame(ReadState.READ)
        val out = HashMap<Int, Double>()
        for (p in listOf(0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x1F, 0x42, 0x46)) {
            if (supported.isNotEmpty() && p !in supported) continue
            try { elm.requestObd("02" + p.hex2() + "00", 2000).forEach { parseMode01(it.data, out) } } catch (_: ElmException) { } // value just stays absent
        }
        return FreezeFrame(ReadState.READ, trig, out)
    }
}
