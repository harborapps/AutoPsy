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
    val obdCodes: Map<DtcKind, Map<Long, List<Dtc>>>,
    val obdEcuNames: Map<Long, String>,
    val modules: List<Module>,
    val notes: List<String>,
    val time: Date = Date(),
) {
    val totalCodes: Int
        get() = obdCodes.values.sumOf { m -> m.values.sumOf { it.size } } + modules.sumOf { it.dtcs.size }

    fun toText(imperial: Boolean = true): String = buildString {
        appendLine("AutoPsy scan report – " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(time))
        appendLine("Vehicle: ${vehicle.display}   VIN: ${vehicle.vin.ifEmpty { "unknown" }}")
        appendLine("Adapter: ${adapter.version} ${adapter.stnId} ${adapter.description}".trim())
        appendLine("Protocol: $protocol   Battery: ${adapter.voltage}")
        monitors?.let {
            appendLine("MIL (check engine): ${if (it.milOn) "ON" else "off"}   emissions codes reported: ${it.dtcCount}")
            appendLine("Readiness: " + it.monitors.filter { m -> m.available }.joinToString { m -> "${m.name} ${if (m.complete) "✓" else "✗"}" })
        }
        appendLine()
        appendLine("== Generic OBD-II (emissions) ==")
        for ((kind, perEcu) in obdCodes) for ((ecu, list) in perEcu) for (d in list)
            appendLine("${kind.label.padEnd(9)} ${d.code}  ${d.description}   [ECU %X]".format(ecu))
        if (obdCodes.values.all { it.values.all { l -> l.isEmpty() } }) appendLine("No emissions codes.")
        appendLine()
        appendLine("== Modules (${modules.size}) ==")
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
        var vin = runCatching { obd.vin() }.getOrNull()
        if (vin == null && elm.vehicleIsCan) {
            vin = runCatching { uds.readDidText(CanAddress(0x7E0, 0x7E8), 0xF190) }.getOrNull()?.takeLast(17)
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
        runCatching { obd.loadSupportedPids() }
        val monitors = runCatching { obd.monitorStatus() }.getOrNull()
        val names = obd.ecuNames()

        val codes = LinkedHashMap<DtcKind, Map<Long, List<Dtc>>>()
        for ((i, k) in listOf(DtcKind.STORED, DtcKind.PENDING, DtcKind.PERMANENT).withIndex()) {
            progress(Progress("Generic ${k.label.lowercase()} codes", 0.07f + i * 0.02f))
            codes[k] = runCatching { obd.readCodes(k) }.getOrElse { log("! mode ${k.label}: ${it.message}"); emptyMap() }
        }

        val modules = if (elm.vehicleIsCan) discoverAndRead(opts, progress, cancelled, notes) else {
            notes += "This vehicle uses a pre-CAN protocol (${Elm327.PROTOCOLS[elm.vehicleProtocol]}). Engine/transmission emissions codes are fully covered; " +
                "ABS/airbag/body modules on these older buses use make-specific protocols that AutoPsy does not speak yet."
            emptyList()
        }
        progress(Progress("Done", 1f))
        return ScanReport(vehicle, elm.info, Elm327.PROTOCOLS[elm.vehicleProtocol] ?: "?", monitors, codes, names, modules, notes)
    }

    // ------------------------------------------------------------------ module discovery

    private fun discoverAndRead(opts: ScanOptions, progress: (Progress) -> Unit, cancelled: () -> Boolean, notes: MutableList<String>): List<Module> {
        val make = vehicle.family
        val found = LinkedHashMap<String, Module>()
        fun add(a: CanAddress, bus: Elm327.Bus) {
            val k = "${bus}:${a.rx}:${a.rxExt}:${a.txExt}"
            if (k !in found) found[k] = Module(a, KnownModules.nameFor(make, a) ?: KnownModules.genericName(a), bus)
        }

        // Phase 1 – known addresses (fast).
        val quick = KnownModules.quickList(make)
        elm.sweepTiming(true)
        try {
            quick.forEachIndexed { i, e ->
                if (cancelled()) return@forEachIndexed
                progress(Progress("Checking known modules", 0.12f + 0.08f * i / quick.size))
                val full = if (e.bits29) 0x1FFFFFFFL else 0x7FFL
                runCatching { elm.probe(e.tx, e.bits29, e.rx, full, e.txExt) }.getOrDefault(emptyList()).forEach { add(it, Elm327.Bus.HS_CAN) }
            }

            if (opts.deep) {
                // Phase 2 – sweep every 11-bit diagnostic ID. Any 0x7xx answer counts (covers +8, VW +0x6A, Nissan +0x20…).
                val ids = (0x700..0x7F7).filter { it != 0x7DF }
                ids.forEachIndexed { i, tx ->
                    if (cancelled()) return@forEachIndexed
                    if (found.values.any { it.address.rx == tx.toLong() && !it.address.bits29 }) return@forEachIndexed
                    if (i % 8 == 0) progress(Progress("Sweeping 11-bit IDs  0x%03X".format(tx), 0.20f + 0.30f * i / ids.size))
                    runCatching { elm.probe(tx.toLong(), false, 0x700, 0x700) }.getOrDefault(emptyList()).forEach { add(it, Elm327.Bus.HS_CAN) }
                }
                if (make == Make.GM) for (tx in 0x240..0x25F) {
                    if (cancelled()) break
                    runCatching { elm.probe(tx.toLong(), false, 0x640, 0x7E0) }.getOrDefault(emptyList()).forEach { add(it, Elm327.Bus.HS_CAN) }
                }
                if (make == Make.BMW) for (ext in 0x00..0x7F) {
                    if (cancelled()) break
                    if (ext % 8 == 0) progress(Progress("BMW sub-addresses 0x%02X".format(ext), 0.50f))
                    runCatching { elm.probe(0x6F1, false, 0x600, 0x700, ext) }.getOrDefault(emptyList()).forEach { add(it, Elm327.Bus.HS_CAN) }
                }
                if (make == Make.TOYOTA) for (ext in 0x00..0xFF) {
                    if (cancelled()) break
                    if (ext % 16 == 0) progress(Progress("Toyota body sub-bus 0x%02X".format(ext), 0.50f))
                    runCatching { elm.probe(0x750, false, 0x758, 0x7FF, ext) }.getOrDefault(emptyList()).forEach { add(it, Elm327.Bus.HS_CAN) }
                }
                // Phase 3 – 29-bit normal-fixed addressing (Honda/Acura, many GM 2020+, Volvo, trucks).
                if (opts.include29Bit) {
                    for (tt in 0x00..0xFF) {
                        if (cancelled()) break
                        if (tt == 0xF1 || tt == 0x33) continue
                        if (tt % 8 == 0) progress(Progress("Sweeping 29-bit addresses 0x%02X".format(tt), 0.50f + 0.20f * tt / 256))
                        val tx = 0x18DA00F1L or (tt.toLong() shl 8)
                        runCatching { elm.probe(tx, true, 0x18DAF100L, 0x1FFFFF00L) }.getOrDefault(emptyList()).forEach { add(it, Elm327.Bus.HS_CAN) }
                    }
                }
            }

            if (opts.includeSecondaryBuses && elm.info.canMsCan && (make == Make.FORD || make == Make.GM || make == Make.MAZDA)) {
                val bus = if (make == Make.GM) Elm327.Bus.SW_CAN else Elm327.Bus.MS_CAN
                if (elm.switchBus(bus)) {
                    for (tx in 0x700..0x7F7) {
                        if (cancelled()) break
                        if (tx % 16 == 0) progress(Progress("Sweeping ${bus.name.replace('_', '-')} 0x%03X".format(tx), 0.70f))
                        runCatching { elm.probe(tx.toLong(), false, 0x700, 0x700) }.getOrDefault(emptyList()).forEach { add(it, bus) }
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
        var currentBus = Elm327.Bus.HS_CAN
        list.forEachIndexed { i, m ->
            if (cancelled()) return@forEachIndexed
            progress(Progress("Reading ${m.name}", 0.72f + 0.27f * i / maxOf(1, list.size)))
            if (m.bus != currentBus) { elm.switchBus(m.bus); currentBus = m.bus }
            readModule(m)
        }
        if (currentBus != Elm327.Bus.HS_CAN) elm.switchBus(Elm327.Bus.HS_CAN)
        elm.resetFilters()
        if (list.isEmpty()) notes += "No modules answered physical addressing. The car may have a gateway that blocks it, or the adapter is a clone that can't set CAN headers."
        return list
    }

    private fun readModule(m: Module) {
        val a = m.address
        try {
            val nameDid = uds.readDidText(a, 0xF197)
            if (nameDid != null && KnownModules.nameFor(vehicle.family, a) == null) m.name = "$nameDid  (${KnownModules.genericName(a)})"
            m.partNumber = uds.readDidText(a, 0xF187)
            m.software = uds.readDidText(a, 0xF189)
            val (proto, res) = uds.readDtcs(a)
            m.protocol = proto
            res.onSuccess { m.dtcs = it; m.error = null }.onFailure { m.error = it.message }
        } catch (e: Exception) {
            m.error = e.message ?: e.toString()
        }
    }

    /** Re-reads codes for the modules from a previous scan (fast – no sweep). */
    fun rescanModules(modules: List<Module>, progress: (Progress) -> Unit) {
        var bus = Elm327.Bus.HS_CAN
        modules.forEachIndexed { i, m ->
            progress(Progress("Re-reading ${m.name}", i.toFloat() / maxOf(1, modules.size)))
            if (m.bus != bus) { elm.switchBus(m.bus); bus = m.bus }
            val (proto, res) = uds.readDtcs(m.address)
            m.protocol = proto
            res.onSuccess { m.dtcs = it; m.error = null }.onFailure { m.error = it.message }
        }
        if (bus != Elm327.Bus.HS_CAN) elm.switchBus(Elm327.Bus.HS_CAN)
        elm.resetFilters()
    }

    // ------------------------------------------------------------------ clearing

    /** Clears generic emissions codes (Mode 04) and every module's DTC memory. */
    fun clearAll(modules: List<Module>, progress: (Progress) -> Unit): List<String> {
        val notes = ArrayList<String>()
        progress(Progress("Clearing emissions codes", 0.05f))
        val obdOk = runCatching { obd.clearCodes() }.getOrDefault(false)
        notes += if (obdOk) "Emissions codes cleared (readiness monitors reset – drive normally to re-run them)."
                 else "Engine computer did not confirm the emissions clear (key on, engine off usually works best)."
        var bus = Elm327.Bus.HS_CAN
        modules.forEachIndexed { i, m ->
            progress(Progress("Clearing ${m.name}", 0.1f + 0.85f * i / maxOf(1, modules.size)))
            if (m.bus != bus) { elm.switchBus(m.bus); bus = m.bus }
            m.clearResult = clearOne(m)
        }
        if (bus != Elm327.Bus.HS_CAN) elm.switchBus(Elm327.Bus.HS_CAN)
        elm.resetFilters()
        if (modules.any { it.clearResult?.contains("security") == true } || vehicle.hasSecurityGateway)
            notes += "Some modules refused with 'security access denied' – that is the Secure Gateway (or a locked module), not a fault in the app."
        progress(Progress("Done", 1f))
        return notes
    }

    fun clearOne(m: Module): String {
        val r = uds.clearDtcs(m.address, m.protocol)
        return when {
            r.ok -> "cleared"
            r.silent -> "no answer"
            else -> "refused – ${r.nrcText}"
        }
    }
}
