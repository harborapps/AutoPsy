package com.harborapps.autopsy.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScanOptions(
    /** Sweep every 11-bit diagnostic ID (and 29-bit / sub-bus IDs) instead of only known addresses. */
    val deep: Boolean = true,
    val include29Bit: Boolean = true,
    /** Ford MS-CAN / GM SW-CAN – only with OBDLink MX/MX+/EX or vLinker FS/MC class adapters. */
    val includeSecondaryBuses: Boolean = false,
)

class ScanReport(
    val vehicle: VehicleId,
    val adapter: AdapterInfo,
    val protocol: String,
    val monitors: MonitorStatus?,
    val generic: Map<DtcKind, CodeRead>,
    val obdEcuNames: Map<Long, String>,
    val modules: List<Module>,
    val notes: List<String>,
    /** The user pressed Stop, so modules may be missing or unread. */
    val stopped: Boolean = false,
    /** False when only the emissions codes were read (a clear without a scan first). */
    val modulesScanned: Boolean = true,
    val time: Date = Date(),
) {
    val totalCodes: Int
        get() = generic.values.sumOf { it.count } + modules.sumOf { it.dtcs.size }

    val unreadModules: Int get() = modules.count { it.error != null }

    class Line(val text: String, val state: ReadState)

    /** One-line verdict, including how much of the car it really covers. */
    val headline: String
        get() = "$totalCodes code(s) found" + when {
            !modulesScanned -> " · modules not scanned"
            unreadModules > 0 -> " · ${modules.size - unreadModules} of ${modules.size} modules read"
            else -> " in ${modules.size} module(s)"
        }

    /** What to say about the emissions codes besides the codes themselves. Says "none" only for kinds that were really read. */
    val genericLines: List<Line>
        get() = buildList {
            fun names(s: ReadState) = generic.filter { it.value.state == s }.keys.map { it.label.lowercase() }
            val failed = generic.filter { it.value.state == ReadState.FAILED }
            for ((k, r) in failed) add(Line("Couldn't read ${k.label.lowercase()} codes: ${r.detail ?: "no answer"}", ReadState.FAILED))
            val read = names(ReadState.READ)
            if (read.isNotEmpty() && generic.values.all { it.count == 0 })
                add(Line("No ${read.joinToString(" or ")} emissions codes.", if (failed.isEmpty()) ReadState.READ else ReadState.NOT_REPORTED))
            val absent = names(ReadState.NOT_REPORTED)
            if (absent.isNotEmpty()) add(Line("This car doesn't report ${absent.joinToString(" or ")} codes.", ReadState.NOT_REPORTED))
        }

    fun toText(imperial: Boolean = true): String = buildString {
        appendLine("AutoPsy scan report – " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(time))
        if (stopped) appendLine("INCOMPLETE: the scan was stopped early.")
        appendLine("Vehicle: ${vehicle.display}   VIN: ${vehicle.vin.ifEmpty { "unknown" }}")
        appendLine("Adapter: ${adapter.version} ${adapter.stnId} ${adapter.description}".trim())
        appendLine("Protocol: $protocol   Battery: ${adapter.voltage}")
        monitors?.let {
            appendLine("MIL (check engine): ${if (it.milOn) "ON" else "off"}   emissions codes reported: ${it.dtcCount}")
            appendLine("Readiness: " + it.monitors.filter { m -> m.available }.joinToString { m -> "${m.name} ${if (m.complete) "✓" else "✗"}" })
        }
        appendLine()
        appendLine("== Generic OBD-II (emissions) ==")
        for ((kind, read) in generic) for ((ecu, list) in read.codes) for (d in list)
            appendLine("${kind.label.padEnd(9)} ${d.code}  ${d.description}   [ECU %X]".format(ecu))
        genericLines.forEach { appendLine(it.text) }
        appendLine()
        appendLine("== Modules (${modules.size}${if (unreadModules > 0) ", $unreadModules not read" else ""}) ==")
        if (!modulesScanned) appendLine("Not scanned.")
        for (m in modules) {
            appendLine("${m.name}  [${m.address.label}${if (m.bus != Elm327.Bus.HS_CAN) " " + m.bus else ""}]  ${m.protocol}" + (m.partNumber?.let { "  P/N $it" } ?: ""))
            m.error?.let { appendLine("   could not read: $it") }
            if (m.error == null && m.dtcs.isEmpty()) appendLine("   no codes")
            for (d in m.dtcs) appendLine("   ${d.fullCode}  ${d.description}" + (d.ftbText?.let { " – $it" } ?: "") + (if (d.statusText.isNotEmpty()) "  (${d.statusText.joinToString()})" else ""))
            m.clearResult?.let { appendLine("   clear: $it") }
        }
        if (notes.isNotEmpty()) { appendLine(); notes.forEach { appendLine("Note: $it") } }
    }
}

class Progress(val message: String, val fraction: Float)

class Scanner(private val elm: Elm327, private val log: (String) -> Unit = {}) {
    val obd = Obd(elm)
    val uds = Uds(elm)
    var vehicle: VehicleId = VehicleId("", null, null); private set

    fun identify(): VehicleId {
        var vin = orNull { obd.vin() }
        if (vin == null && elm.vehicleIsCan) {
            vin = orNull { uds.readDidText(CanAddress(0x7E0, 0x7E8), 0xF190) }?.takeLast(17)
            elm.resetFilters()
        }
        vehicle = Vin.decode(vin ?: "")
        return vehicle
    }

    fun scan(opts: ScanOptions, progress: (Progress) -> Unit, cancelled: () -> Boolean): ScanReport {
        val notes = ArrayList<String>()
        progress(Progress("Reading vehicle ID", 0.02f))
        if (vehicle.vin.isEmpty()) identify()
        if (vehicle.hasSecurityGateway)
            notes += "This ${vehicle.display} has a Secure Gateway. Codes can be read, but clearing non-emissions modules needs an AutoAuth-unlocked tool or a bypass cable."

        progress(Progress("Emissions status", 0.05f))
        orNull { obd.loadSupportedPids() }
        val names = obd.ecuNames()
        val (monitors, codes) = readGeneric { k, i -> progress(Progress("Generic ${k.label.lowercase()} codes", 0.07f + i * 0.02f)) }

        var stopped = false
        val stopCheck = { cancelled().also { if (it) stopped = true } }
        val modules = if (elm.vehicleIsCan) discoverAndRead(opts, progress, stopCheck, notes) else {
            notes += "This vehicle uses a pre-CAN protocol (${Elm327.PROTOCOLS[elm.vehicleProtocol]}). Engine/transmission emissions codes are fully covered; " +
                "ABS/airbag/body modules on these older buses use make-specific protocols that AutoPsy does not speak yet."
            emptyList()
        }
        progress(Progress("Done", 1f))
        return ScanReport(vehicle, elm.info, Elm327.PROTOCOLS[elm.vehicleProtocol] ?: "?", monitors, codes, names, modules, notes, stopped)
    }

    /**
     * Reads emissions codes and cross-checks them against the count the car itself reports, so silence or a lost
     * message is never mistaken for a clean car.
     */
    fun readGeneric(progress: (DtcKind, Int) -> Unit = { _, _ -> }): Pair<MonitorStatus?, Map<DtcKind, CodeRead>> {
        val monitors = try { obd.monitorStatus() } catch (e: ElmException) { log("! monitor status: ${e.message}"); null }
        val out = LinkedHashMap<DtcKind, CodeRead>()
        for ((i, k) in listOf(DtcKind.STORED, DtcKind.PENDING, DtcKind.PERMANENT).withIndex()) {
            progress(k, i)
            val r = obd.readCodes(k)
            r.detail?.let { log("! ${k.label} codes: $it") }
            out[k] = when {
                k == DtcKind.STORED && r.state == ReadState.NOT_REPORTED ->
                    // Older cars may stay silent when there is nothing to report, but only believe it if they say "0 codes" elsewhere.
                    if (monitors?.dtcCount == 0) CodeRead(emptyMap(), ReadState.READ)
                    else CodeRead(emptyMap(), ReadState.FAILED, monitors?.let { "the car says it has ${it.dtcCount} but didn't send them" } ?: "the car didn't answer")
                k == DtcKind.STORED && r.state == ReadState.READ && monitors != null && r.count < monitors.dtcCount ->
                    CodeRead(r.codes, ReadState.FAILED, "the car says it has ${monitors.dtcCount}, but only ${r.count} arrived")
                k != DtcKind.STORED && r.state == ReadState.NOT_REPORTED && monitors == null && out[DtcKind.STORED]?.state != ReadState.READ ->
                    CodeRead(emptyMap(), ReadState.FAILED, "the car didn't answer")
                else -> r
            }
        }
        return monitors to out
    }

    /** Emissions codes only, for showing the result of a clear when no full scan was done. */
    private fun emissionsReport(monitors: MonitorStatus?, codes: Map<DtcKind, CodeRead>) =
        ScanReport(vehicle, elm.info, Elm327.PROTOCOLS[elm.vehicleProtocol] ?: "?", monitors, codes, obd.ecuNames(), emptyList(),
            listOf("Only emissions codes were cleared and re-read. Run a full scan to check every module."), modulesScanned = false)

    /** Re-reads everything after a clear. [before] is the report the clear was based on, if there was one. */
    fun reportAfterClear(before: ScanReport?, progress: (Progress) -> Unit): ScanReport {
        progress(Progress("Re-reading codes", 0f))
        var (monitors, codes) = readGeneric()
        if (codes.values.any { it.state == ReadState.FAILED }) { // ECUs often restart after a clear: give them a moment
            Thread.sleep(1500)
            val again = readGeneric(); monitors = again.first; codes = again.second
        }
        if (before == null || !before.modulesScanned) return emissionsReport(monitors, codes)
        rescanModules(before.modules, progress)
        return ScanReport(before.vehicle, before.adapter, before.protocol, monitors, codes, before.obdEcuNames, before.modules, before.notes, before.stopped)
    }

    // ------------------------------------------------------------------ module discovery

    private fun discoverAndRead(opts: ScanOptions, progress: (Progress) -> Unit, cancelled: () -> Boolean, notes: MutableList<String>): List<Module> {
        val make = vehicle.family
        val found = LinkedHashMap<String, Module>()
        var probeErrors = 0
        fun probe(bus: Elm327.Bus, tx: Long, bits29: Boolean, filterId: Long, mask: Long, txExt: Int? = null): List<CanAddress> =
            try { elm.probe(tx, bits29, filterId, mask, txExt) }
            catch (e: ElmException) { probeErrors++; log("! ${bus.name} %X: ${e.message}".format(tx)); emptyList() }
        fun add(a: CanAddress, bus: Elm327.Bus) {
            val k = "${bus}:${a.rx}:${a.rxExt}:${a.txExt}"
            if (k !in found) found[k] = Module(a, KnownModules.nameFor(make, a) ?: KnownModules.genericName(a), bus)
        }

        // Phase 1 – known addresses (fast).
        val quick = KnownModules.quickList(make)
        elm.sweepTiming(true)
        try {
            for ((i, e) in quick.withIndex()) {
                if (cancelled()) break
                progress(Progress("Checking known modules", 0.12f + 0.08f * i / quick.size))
                val full = if (e.bits29) 0x1FFFFFFFL else 0x7FFL
                probe(Elm327.Bus.HS_CAN, e.tx, e.bits29, e.rx, full, e.txExt).forEach { add(it, Elm327.Bus.HS_CAN) }
            }

            if (opts.deep) {
                // Phase 2 – sweep every 11-bit diagnostic ID. Any 0x7xx answer counts (covers +8, VW +0x6A, Nissan +0x20…).
                val ids = (0x700..0x7F7).filter { it != 0x7DF }
                for ((i, tx) in ids.withIndex()) {
                    if (cancelled()) break
                    if (found.values.any { it.address.rx == tx.toLong() && !it.address.bits29 }) continue
                    if (i % 8 == 0) progress(Progress("Sweeping 11-bit IDs  0x%03X".format(tx), 0.20f + 0.30f * i / ids.size))
                    probe(Elm327.Bus.HS_CAN, tx.toLong(), false, 0x700, 0x700).forEach { add(it, Elm327.Bus.HS_CAN) }
                }
                if (make == Make.GM) for (tx in 0x240..0x25F) {
                    if (cancelled()) break
                    probe(Elm327.Bus.HS_CAN, tx.toLong(), false, 0x640, 0x7E0).forEach { add(it, Elm327.Bus.HS_CAN) }
                }
                if (make == Make.BMW) for (ext in 0x00..0x7F) {
                    if (cancelled()) break
                    if (ext % 8 == 0) progress(Progress("BMW sub-addresses 0x%02X".format(ext), 0.50f))
                    probe(Elm327.Bus.HS_CAN, 0x6F1, false, 0x600, 0x700, ext).forEach { add(it, Elm327.Bus.HS_CAN) }
                }
                if (make == Make.TOYOTA) for (ext in 0x00..0xFF) {
                    if (cancelled()) break
                    if (ext % 16 == 0) progress(Progress("Toyota body sub-bus 0x%02X".format(ext), 0.50f))
                    probe(Elm327.Bus.HS_CAN, 0x750, false, 0x758, 0x7FF, ext).forEach { add(it, Elm327.Bus.HS_CAN) }
                }
                // Phase 3 – 29-bit normal-fixed addressing (Honda/Acura, many GM 2020+, Volvo, trucks).
                if (opts.include29Bit) {
                    for (tt in 0x00..0xFF) {
                        if (cancelled()) break
                        if (tt == 0xF1 || tt == 0x33) continue
                        if (tt % 8 == 0) progress(Progress("Sweeping 29-bit addresses 0x%02X".format(tt), 0.50f + 0.20f * tt / 256))
                        val tx = 0x18DA00F1L or (tt.toLong() shl 8)
                        probe(Elm327.Bus.HS_CAN, tx, true, 0x18DAF100L, 0x1FFFFF00L).forEach { add(it, Elm327.Bus.HS_CAN) }
                    }
                }
            }

            if (opts.includeSecondaryBuses && elm.info.canMsCan && (make == Make.FORD || make == Make.GM || make == Make.MAZDA)) {
                val bus = if (make == Make.GM) Elm327.Bus.SW_CAN else Elm327.Bus.MS_CAN
                if (elm.switchBus(bus)) {
                    for (tx in 0x700..0x7F7) {
                        if (cancelled()) break
                        if (tx % 16 == 0) progress(Progress("Sweeping ${bus.name.replace('_', '-')} 0x%03X".format(tx), 0.70f))
                        probe(bus, tx.toLong(), false, 0x700, 0x700).forEach { add(it, bus) }
                    }
                    elm.switchBus(Elm327.Bus.HS_CAN)
                } else notes += "Your adapter could not switch to ${bus.name.replace('_', '-')}; modules on that bus were skipped."
            }
        } finally {
            elm.sweepTiming(false)
            elm.resetFilters()
        }

        // Read each module.
        val list = found.values.toList()
        for ((i, m) in list.withIndex()) {
            if (cancelled()) break
            progress(Progress("Reading ${m.name}", 0.72f + 0.27f * i / maxOf(1, list.size)))
            if (onBus(m)) readModule(m) else m.error = NO_BUS
        }
        backToMainBus()
        elm.resetFilters()
        if (probeErrors > 0) notes += "$probeErrors module address(es) couldn't be checked because of adapter or bus errors, so some modules may be missing."
        if (cancelled()) notes += "Scan stopped early: modules may be missing, and the ones marked \"?\" weren't read."
        else if (list.isEmpty()) notes += "No modules answered physical addressing. The car may have a gateway that blocks it, or the adapter is a clone that can't set CAN headers."
        return list
    }

    private var currentBus = Elm327.Bus.HS_CAN

    /** Moves the adapter to the module's bus. If that fails the module must be skipped: the same ID may be someone else on this bus. */
    private fun onBus(m: Module): Boolean {
        if (m.bus == currentBus) return true
        return elm.switchBus(m.bus).also { if (it) currentBus = m.bus }
    }

    private fun backToMainBus() {
        if (currentBus != Elm327.Bus.HS_CAN) { elm.switchBus(Elm327.Bus.HS_CAN); currentBus = Elm327.Bus.HS_CAN }
    }

    private fun reread(m: Module) {
        if (!onBus(m)) { m.dtcs = emptyList(); m.error = NO_BUS; return }
        val (proto, res) = uds.readDtcs(m.address)
        if (proto != "?") m.protocol = proto
        res.onSuccess { m.dtcs = it; m.error = null }.onFailure { m.dtcs = emptyList(); m.error = it.message ?: "no answer" }
    }

    private fun readModule(m: Module) {
        val a = m.address
        try {
            val nameDid = uds.readDidText(a, 0xF197)
            if (nameDid != null && KnownModules.nameFor(vehicle.family, a) == null) m.name = "$nameDid  (${KnownModules.genericName(a)})"
            m.partNumber = uds.readDidText(a, 0xF187)
            m.software = uds.readDidText(a, 0xF189)
            reread(m)
        } catch (e: ElmException) {
            m.error = e.message ?: e.toString()
        }
    }

    /** Re-reads codes for the modules from a previous scan (fast – no sweep). */
    fun rescanModules(modules: List<Module>, progress: (Progress) -> Unit) {
        modules.forEachIndexed { i, m ->
            progress(Progress("Re-reading ${m.name}", i.toFloat() / maxOf(1, modules.size)))
            reread(m)
        }
        backToMainBus()
        elm.resetFilters()
    }

    // ------------------------------------------------------------------ clearing

    /** Clears generic emissions codes (Mode 04) and every module's DTC memory. */
    fun clearAll(modules: List<Module>, progress: (Progress) -> Unit): List<String> {
        val notes = ArrayList<String>()
        progress(Progress("Clearing emissions codes", 0.05f))
        notes += try { describe(obd.clearCodes()) } catch (e: ElmException) { "Emissions codes were not confirmed cleared: ${e.message}. $KEY_ON" }
        modules.forEachIndexed { i, m ->
            progress(Progress("Clearing ${m.name}", 0.1f + 0.85f * i / maxOf(1, modules.size)))
            m.clearResult = clearOne(m)
        }
        backToMainBus()
        elm.resetFilters()
        if (modules.any { it.clearResult?.contains("security") == true } || vehicle.hasSecurityGateway)
            notes += "Some modules refused with 'security access denied' – that is the Secure Gateway (or a locked module), not a fault in the app."
        progress(Progress("Done", 1f))
        return notes
    }

    private fun describe(c: ClearOutcome): String {
        if (c.complete) return "Emissions codes cleared (readiness monitors reset – drive normally to re-run them)."
        val problems = c.refused.map { (ecu, why) -> "ECU %X refused: $why".format(ecu) } + c.silent.map { "ECU %X didn't confirm".format(it) }
        return when {
            c.cleared.isNotEmpty() -> "Emissions codes only partly cleared. ${problems.joinToString("; ")}. $KEY_ON"
            problems.isNotEmpty() -> "Emissions codes not cleared. ${problems.joinToString("; ")}. $KEY_ON"
            else -> "Engine computer did not confirm the emissions clear. $KEY_ON"
        }
    }

    fun clearOne(m: Module): String {
        if (!onBus(m)) return "not cleared – $NO_BUS"
        val r = uds.clearDtcs(m.address, m.protocol)
        return when {
            r.ok -> "cleared"
            r.error != null -> "not confirmed – ${r.error}"
            r.silent -> "no answer"
            else -> "refused – ${r.nrcText}"
        }
    }

    private companion object {
        const val NO_BUS = "the adapter couldn't switch to this module's bus"
        const val KEY_ON = "Key on, engine off usually works best."
    }
}
