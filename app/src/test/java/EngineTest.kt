import com.harborapps.autopsy.core.*

fun check(cond: Boolean, what: String) {
    println((if (cond) "PASS  " else "FAIL  ") + what)
    if (!cond) failures++
}
var failures = 0

fun runChecks(verbose: Boolean = false): Int {
    val sim = SimTransport()
    sim.open()
    val elm = Elm327(sim) { if (verbose) println("    $it") }
    val info = elm.initialize()
    check(info.version.contains("ELM327"), "adapter identified: ${info.version} stn=${info.isStn}")
    check(elm.connectVehicle(), "vehicle connected, protocol ${elm.vehicleProtocol}")
    check(elm.vehicleProtocol == 6, "protocol = CAN 11-bit 500k")

    val sc = Scanner(elm) { if (verbose) println("    $it") }
    val v = sc.identify()
    check(v.vin == "1FTFW1ET5DFC10312", "VIN ${v.vin}")
    check(v.make == "Ford" && v.year == 2013, "decoded ${v.display}")

    val pids = sc.obd.loadSupportedPids()
    check(0x0C in pids && 0x0D in pids && 0x05 in pids, "supported PIDs: ${pids.sorted().joinToString { it.toString(16) }}")
    val live = sc.obd.read(listOf(Pids.byId[0x0C]!!, Pids.byId[0x0D]!!, Pids.byId[0x05]!!))
    check(live[0x0C] == 1726.0 && live[0x0D] == 50.0 && live[0x05] == 83.0, "multi-PID live data $live")

    val ff = sc.obd.freezeFrame()
    check(ff.code == "P0301" && ff.values[0x0C] == 750.0, "freeze frame ${ff.code} ${ff.values}")

    var lastP = 0f
    val rep = sc.scan(ScanOptions(deep = true), { p -> lastP = p.fraction; if (verbose) println("  .. ${p.message}") }, { false })
    print(rep.toText())
    val stored = rep.generic[DtcKind.STORED]!!.codes.values.flatten().map { it.code }
    check(stored == listOf("P0301", "P0420"), "generic stored codes $stored")
    check(rep.generic[DtcKind.PENDING]!!.codes.values.flatten().map { it.code } == listOf("P0171"), "pending P0171")
    check(rep.monitors?.milOn == true, "MIL on")
    val names = rep.modules.map { it.address.label }
    check(rep.modules.size == 6, "found 6 modules: $names")
    val abs = rep.modules.first { it.address.tx == 0x760L }
    check(abs.dtcs.map { it.fullCode } == listOf("C1210-00"), "ABS codes ${abs.dtcs.map { it.fullCode }}")
    val kwp = rep.modules.first { it.address.tx == 0x713L }
    check(kwp.address.rx == 0x77DL && kwp.protocol == "KWP2000" && kwp.dtcs.map { it.code } == listOf("P0123"), "VW-style 0x713→0x77D via KWP fallback: ${kwp.dtcs.map { it.code }}")
    val honda = rep.modules.firstOrNull { it.address.bits29 }
    check(honda != null && honda.dtcs.map { it.fullCode } == listOf("U1100-00"), "29-bit module 0x28 codes ${honda?.dtcs?.map { it.fullCode }}")
    val pcm = rep.modules.first { it.address.tx == 0x7E0L }
    check(pcm.partNumber == "DL3A-12A650-ARB", "PCM part number ${pcm.partNumber}")
    check(lastP == 1f, "progress reached 100%")

    // Extended addressing (manual ISO-TP with flow control we send ourselves)
    val ext = sc.uds.readDtcs(CanAddress(0x750, 0x758, txExt = 0x40, rxExt = 0x40))
    check(ext.second.getOrNull()?.map { it.fullCode } == listOf("B1231-11", "B2000-13"), "Toyota-style extended addressing: ${ext.second.getOrNull()?.map { it.fullCode }}")

    // Clear everything
    val notes = sc.clearAll(rep.modules) { }
    notes.forEach { println("  note: $it") }
    val bcm = rep.modules.first { it.address.tx == 0x726L }
    check(bcm.clearResult?.contains("security") == true, "BCM refusal explained: ${bcm.clearResult}")
    check(abs.clearResult == "cleared", "ABS cleared after response-pending: ${abs.clearResult}")
    sc.rescanModules(rep.modules) { }
    check(abs.dtcs.isEmpty() && pcm.dtcs.isEmpty(), "re-read shows codes gone")
    check(sc.obd.readCodes(DtcKind.STORED).codes.values.flatten().isEmpty(), "generic codes gone after Mode 04")

    // Parser edge cases
    check(Dtc.decode(0xC1, 0x21) == "U0121" && Dtc.decode(0x41, 0x23) == "C0123" && Dtc.decode(0x91, 0x23) == "B1123", "DTC letter decoding")
    check(Vin.decode("5YJ3E1EA7KF123456").let { it.make == "Tesla" && it.year == 2019 }, "VIN year/make Tesla 2019")
    check(Vin.decode("1J4FA49S01P123456").let { it.make == "Jeep" && it.year == 2001 }, "VIN Jeep 2001")
    check(Vin.decode("1C4RJFAG5JC123456").hasSecurityGateway, "2018 Jeep flagged for Secure Gateway")
    check(DtcDescriptions.describe("P0302") == "Cylinder 2 Misfire Detected", "misfire description")
    check(DtcDescriptions.describe("P0755") == "Shift Solenoid B Malfunction", "solenoid description")
    check(DtcDescriptions.describe("P1450").startsWith("Manufacturer"), "manufacturer-specific flagged")

    // A clone that rejects ATCRA should still work for generic OBD
    val cl = Elm327(SimTransport(clone = true).also { it.open() })
    cl.initialize(); check(cl.connectVehicle() && !cl.info.isStn, "clone adapter connects (no ST commands, no CRA)")
    check(Obd(cl).readCodes(DtcKind.STORED).codes.values.flatten().size == 2, "clone reads generic codes")

    println(if (failures == 0) "\nALL PASSED" else "\n$failures FAILED")
    return failures
}

class EngineTest {
    @org.junit.Test fun simulatedCarEndToEnd() { org.junit.Assert.assertEquals("failed checks", 0, runChecks()) }
}
