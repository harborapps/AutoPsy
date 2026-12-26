import com.harborapps.autopsy.core.*
import java.io.IOException

/**
 * The simulated car with something going wrong. [rule] sees each command (no spaces) and returns null to pass it on,
 * [DROP] to kill the link, or the raw text the adapter should answer instead.
 */
class FaultyTransport(val sim: SimTransport = SimTransport()) : Transport {
    companion object { const val DROP = "<drop>" }
    override val kind = Transport.Kind.SIMULATOR
    override val label = "Faulty simulator"
    override val isOpen get() = true // like Bluetooth and Wi-Fi sockets, which keep claiming to be connected
    var rule: (String) -> String? = { null }
    /** Commands that reached the car, with the header they went out on. */
    val sent = ArrayList<Pair<String, Long>>()
    private val answers = ArrayDeque<ByteArray>()
    private var dead = false

    override fun open() = sim.open()
    override fun close() {}
    override fun write(data: ByteArray) {
        if (dead) throw IOException("link lost")
        val c = String(data).trim().replace(" ", "")
        when (val r = rule(c)) {
            null -> { sent += c to sim.sh; sim.write(data) }
            DROP -> { dead = true; throw IOException("link lost") }
            else -> { sent += c to sim.sh; answers.addLast((r + "\r\r>").toByteArray()) }
        }
    }
    override fun read(timeoutMs: Long): ByteArray? {
        if (dead) throw IOException("link lost")
        return answers.removeFirstOrNull() ?: sim.read(minOf(timeoutMs, 100))
    }
}

/** Every test here is a case where AutoPsy once showed good news it had no right to. */
class FaultTest {
    private class Rig(val t: FaultyTransport, val elm: Elm327, val sc: Scanner)

    private val quick = ScanOptions(deep = false)
    private fun isSetup(c: String) = c.startsWith("AT") || c.startsWith("ST") || c == "X"
    private fun rig(): Rig {
        val t = FaultyTransport(); t.open()
        val e = Elm327(t); e.initialize(); must(e.connectVehicle(), "connects")
        val s = Scanner(e); s.identify(); s.obd.loadSupportedPids()
        return Rig(t, e, s)
    }
    private fun Rig.scan(cancelled: () -> Boolean = { false }, progress: (Progress) -> Unit = {}) = sc.scan(quick, progress, cancelled)
    private fun must(ok: Boolean, what: String) { if (!ok) throw AssertionError(what) }
    private fun <T> same(want: T, got: T, what: String) = must(want == got, "$what: expected $want, got $got")
    private fun throwsLinkLost(what: String, block: () -> Unit) {
        try { block() } catch (e: IOException) { must(e !is ElmException, "$what: link loss must not look like a car error"); return }
        throw AssertionError("$what: expected the lost link to be reported")
    }
    private fun claimsClean(r: ScanReport) = r.genericLines.any { it.state == ReadState.READ } || "no codes" in r.toText()
    private val Module.codes get() = dtcs.map { it.code }

    // 1. failed reads
    @org.junit.Test fun healthyScanStillReadsEverything() {
        val r = rig().scan()
        same(3, r.generic.values.sumOf { it.count }, "generic codes"); same(0, r.unreadModules, "unread modules"); must(!r.stopped, "complete")
        must(r.generic.values.all { it.state == ReadState.READ }, "all kinds read")
    }
    @org.junit.Test fun silentOrFailingCarIsNotClean() {
        for (answer in listOf("NO DATA", "CAN ERROR", "UNABLE TO CONNECT", "?")) {
            val x = rig(); x.t.rule = { if (isSetup(it)) null else answer }
            val r = x.scan()
            must(!claimsClean(r), "$answer must not look clean:\n${r.toText()}")
            must(r.generic.values.all { it.state == ReadState.FAILED }, "$answer: every kind failed")
        }
    }
    @org.junit.Test fun oneFailedServiceIsReported() {
        val x = rig(); x.t.rule = { if (it == "03") "BUS ERROR" else null }
        val r = x.scan()
        same(ReadState.FAILED, r.generic[DtcKind.STORED]!!.state, "stored"); must("Couldn't read stored codes" in r.toText(), "shown in the report")
    }
    @org.junit.Test fun codeCountMismatchIsReported() {
        val x = rig(); x.t.rule = { if (it == "03") "7E8 04 43 01 03 01 55 55 55" else null } // car says 2, sends 1
        val s = x.scan().generic[DtcKind.STORED]!!
        same(ReadState.FAILED, s.state, "stored"); same(1, s.count, "the code that did arrive is kept")
    }
    @org.junit.Test fun missingOptionalServiceIsNotAnError() {
        val x = rig(); x.t.rule = { if (it == "0A") "NO DATA" else null }
        same(ReadState.NOT_REPORTED, x.scan().generic[DtcKind.PERMANENT]!!.state, "permanent codes on an older car")
    }
    @org.junit.Test fun olderCarSilenceIsCheckedAgainstItsOwnCount() {
        for ((status, want) in listOf("00" to ReadState.READ, "82" to ReadState.FAILED)) {
            val t = oldCar(status, "NO DATA"); val e = Elm327(t); e.initialize(); must(e.connectVehicle(), "connects")
            same(ReadState.READ.takeIf { want == it } ?: ReadState.FAILED, Scanner(e).scan(quick, {}, { false }).generic[DtcKind.STORED]!!.state, "status byte $status")
        }
    }
    @org.junit.Test fun lostLinkOnOlderCarIsNotClean() {
        val e = Elm327(oldCar("82", FaultyTransport.DROP)); e.initialize(); must(e.connectVehicle(), "connects")
        throwsLinkLost("scan") { Scanner(e).scan(quick, {}, { false }) }
    }
    private fun oldCar(status: String, mode03: String) = FaultyTransport().also { t ->
        t.open()
        t.rule = { c -> when {
            c == "0100" -> "48 6B 10 41 00 BE 3E A8 13 C7"; c == "0101" -> "48 6B 10 41 01 $status 07 65 04 00"
            c == "ATDPN" -> "2"; c == "03" -> mode03; isSetup(c) -> null; else -> "NO DATA"
        } }
    }

    // 2. stopping a scan
    @org.junit.Test fun stoppedScanLeavesModulesUnread() {
        val x = rig(); var stop = false
        val r = x.scan({ stop }) { if (it.message.startsWith("Reading Engine")) stop = true }
        must(r.stopped, "marked incomplete"); must("INCOMPLETE" in r.toText(), "the report says so")
        for (m in r.modules.drop(1)) must(m.error != null, "${m.name} must not look healthy")
        must("no codes" !in r.toText(), "no module may claim to be clean:\n${r.toText()}")
    }

    // 3. lost frames
    @org.junit.Test fun lostFrameNeverChangesTheCodeList() {
        val whole = listOf("7E8 10 17 59 02 FF 03 01 00", "7E8 21 2F 04 20 00 2F 01 71", "7E8 22 00 2F 04 55 00 2F 01", "7E8 23 28 00 2F 55 55 55 55")
        val pcm = CanAddress(0x7E0, 0x7E8)
        fun read(vararg answers: List<String>): Result<List<Dtc>> {
            val x = rig(); val left = ArrayDeque(answers.toList())
            x.t.rule = { if (it == "1902FF") (if (left.size > 1) left.removeFirst() else left.first()).joinToString("\r") else null }
            return x.sc.uds.readDtcs(pcm).second
        }
        val all = listOf("P0301", "P0420", "P0171", "P0455", "P0128")
        same(all, read(whole).getOrThrow().map { it.code }, "complete answer")
        for (i in whole.indices) {
            val holed = whole.filterIndexed { n, _ -> n != i }
            must(read(holed).isFailure, "frame $i lost twice must be an error")
            same(all, read(holed, whole).getOrThrow().map { it.code }, "frame $i lost once is recovered by asking again")
        }
        must(read(whole.dropLast(1) + "7E8 23 28 <RX ERROR").isFailure, "a garbled frame is an error")
        must(read(listOf(whole[0], whole[2], whole[1], whole[3])).isFailure, "frames out of order are an error")
    }

    // 4. terminal
    @org.junit.Test fun terminalCommandsDontLeakIntoScans() {
        for (cmd in listOf("ATSH760", "ATZ", "ATH0", "ATCAF0", "ATCRA768", "ATSP7", "ATE1", "ATS0")) {
            val x = rig(); x.sc.obd.readCodes(DtcKind.STORED); x.elm.terminal(cmd)
            val r = x.scan()
            same(3, r.generic.values.sumOf { it.count }, "generic codes after $cmd"); same(4, r.modules.size, "modules after $cmd"); same(0, r.unreadModules, "unread after $cmd")
        }
    }
    @org.junit.Test fun terminalKeepsItsOwnSettingsBetweenCommands() {
        val x = rig(); x.elm.terminal("ATSH760"); x.elm.terminal("22F197")
        same(0x760L, x.t.sent.last().second, "header used by the second command")
    }

    // 5 + 6. clearing
    @org.junit.Test fun clearIsNeverSentToTheWrongModule() {
        val x = rig(); val abs = x.scan().modules.first { it.address.tx == 0x760L }
        x.sc.obd.readCodes(DtcKind.STORED); x.t.sent.clear()
        x.t.rule = { if (it.startsWith("ATSH760")) "?" else null }
        must(x.sc.clearOne(abs) != "cleared", "not reported as cleared")
        must(x.t.sent.none { it.first.startsWith("14") }, "no clear may leave the adapter: ${x.t.sent}")
    }
    @org.junit.Test fun clearGoesToTheRightModule() {
        val x = rig(); val abs = x.scan().modules.first { it.address.tx == 0x760L }; x.t.sent.clear()
        same("cleared", x.sc.clearOne(abs), "ABS")
        must(x.t.sent.filter { it.first.startsWith("14") }.let { s -> s.isNotEmpty() && s.all { it.second == 0x760L } }, "sent to 760 only")
    }
    @org.junit.Test fun partialClearIsNotSuccess() {
        val ok = "7E8 01 44 55 55 55 55 55 55"
        for ((answer, word) in listOf("$ok\r7E9 03 7F 04 22 55 55 55 55" to "7E9 refused", ok to "7E9 didn't confirm")) {
            val x = rig(); x.t.rule = { if (it == "04") answer else null }
            val note = x.sc.clearAll(emptyList()) {}.first()
            must("partly" in note && word in note, "note was: $note")
        }
        must(rig().sc.clearAll(emptyList()) {}.first().startsWith("Emissions codes cleared"), "a full clear still says so")
    }
    @org.junit.Test fun failedRereadAfterClearIsNotClean() {
        val x = rig(); val before = x.scan(); x.sc.clearAll(before.modules) {}
        x.t.rule = { if (isSetup(it)) null else "CAN ERROR" }
        val after = x.sc.reportAfterClear(before) {}
        must(!claimsClean(after), after.toText()); same(after.modules.size, after.unreadModules, "unread modules")
    }

    // 7. link loss while connecting
    @org.junit.Test fun lostLinkWhileConnectingIsRecognisable() {
        val t = FaultyTransport(); t.open(); val e = Elm327(t); e.initialize()
        t.rule = { if (it == "0100") FaultyTransport.DROP else null }
        throwsLinkLost("connect") { e.connectVehicle() }
        val x = rig(); x.t.rule = { if (it == "0902") FaultyTransport.DROP else null }
        throwsLinkLost("identify") { x.sc.identify() }
    }

    // 8 – 11
    @org.junit.Test fun liveDataIsEmptyWhenCarStops() {
        val x = rig(); x.t.rule = { if (it.startsWith("01")) "NO DATA" else null }
        same(emptyMap<Int, Double>(), x.sc.obd.read(listOf(Pids.byId[0x0C]!!, Pids.byId[0x05]!!)), "values")
    }
    @org.junit.Test fun freezeFrameTellsNoneFromUnknown() {
        for ((answer, want) in listOf("CAN ERROR" to ReadState.FAILED, "NO DATA" to ReadState.NOT_REPORTED, "7E8 05 42 02 00 00 00 55 55" to ReadState.READ)) {
            val x = rig(); x.t.rule = { if (it == "020200") answer else null }
            val f = x.sc.obd.freezeFrame(); same(want, f.state, answer); same(null, f.code, answer)
        }
    }
    @org.junit.Test fun oxygenSensorDescriptions() {
        val want = mapOf("P0135" to "Heater Circuit Malfunction (Bank 1 Sensor 1)", "P0140" to "No Activity Detected (Bank 1 Sensor 2)", "P0141" to "Heater Circuit Malfunction (Bank 1 Sensor 2)",
            "P0146" to "No Activity Detected (Bank 1 Sensor 3)", "P0160" to "No Activity Detected (Bank 2 Sensor 2)", "P0161" to "Heater Circuit Malfunction (Bank 2 Sensor 2)")
        for ((c, d) in want) must(DtcDescriptions.describe(c).endsWith(d), "$c = ${DtcDescriptions.describe(c)}")
        must("O2 Sensor" !in DtcDescriptions.describe("P013A"), "P013A is a different code")
    }
    @org.junit.Test fun clearWithoutScanStillShowsAResult() {
        val x = rig(); x.sc.clearAll(emptyList()) {}
        val r = x.sc.reportAfterClear(null) {}
        must(!r.modulesScanned && "not scanned" in r.headline, "says modules weren't checked: ${r.headline}")
        same(ReadState.READ, r.generic[DtcKind.STORED]!!.state, "stored codes were re-read")
    }
}
