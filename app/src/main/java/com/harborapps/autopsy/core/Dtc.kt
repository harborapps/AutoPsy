package com.harborapps.autopsy.core

enum class DtcKind(val label: String) {
    STORED("Stored"), PENDING("Pending"), PERMANENT("Permanent"), MODULE("Module")
}

/** A trouble code. [code] is the SAE form (P0301); [ftb] is the UDS failure-type byte if any. */
data class Dtc(
    val code: String,
    val kind: DtcKind,
    val ftb: Int? = null,
    val status: Int? = null,
) {
    val fullCode: String get() = if (ftb != null) "$code-${ftb.hex2()}" else code
    val description: String get() = DtcDescriptions.describe(code)
    val ftbText: String? get() = ftb?.let { DtcDescriptions.failureType(it) }
    val statusText: List<String> get() = status?.let { DtcDescriptions.statusBits(it) } ?: emptyList()
    val isManufacturerSpecific: Boolean get() = DtcDescriptions.isManufacturer(code)
    /** UDS status bit 3 = confirmed, bit 0 = failing right now. */
    val active: Boolean get() = status?.let { it and 0x01 != 0 } ?: (kind != DtcKind.PENDING)

    companion object {
        private val LETTER = charArrayOf('P', 'C', 'B', 'U')

        /** Two bytes (SAE J2012) → "P0301". */
        fun decode(a: Int, b: Int): String =
            "${LETTER[a shr 6]}${(a shr 4) and 0x03}${"%X".format(a and 0x0F)}${"%02X".format(b)}"
    }
}

object DtcDescriptions {
    private val table = HashMap<String, String>()

    fun isManufacturer(code: String): Boolean {
        if (code.length < 2) return false
        val d = code[1]
        return when (code[0]) {
            'P' -> d == '1' || (d == '3' && code[2] in '0'..'3')
            else -> d == '1' || d == '2'
        }
    }

    fun describe(code: String): String {
        table[code]?.let { return it }
        if (isManufacturer(code)) return "Manufacturer-specific code – meaning depends on make/model"
        return rangeHint(code)
    }

    private fun rangeHint(code: String): String {
        val sys = code[0]; val n = code.substring(1)
        return when (sys) {
            'P' -> when {
                n.startsWith("00") || n.startsWith("01") || n.startsWith("02") -> "Fuel and air metering"
                n.startsWith("03") -> "Ignition system or misfire"
                n.startsWith("04") -> "Auxiliary emission controls"
                n.startsWith("05") -> "Vehicle speed, idle control or auxiliary inputs"
                n.startsWith("06") -> "Computer or auxiliary outputs"
                n.startsWith("07") || n.startsWith("08") || n.startsWith("09") -> "Transmission"
                n.startsWith("0A") -> "Hybrid / EV propulsion"
                n.startsWith("2") -> "Fuel/air metering or emission controls (SAE)"
                n.startsWith("3") -> "Fuel/air metering, ignition or cylinder deactivation (SAE)"
                else -> "Powertrain"
            }
            'B' -> "Body (generic)"
            'C' -> "Chassis (generic)"
            'U' -> "Network / communication (generic)"
            else -> "Unknown"
        }
    }

    fun failureType(ftb: Int): String = FTB[ftb] ?: when (ftb shr 4) {
        0x0 -> "General failure information"
        0x1 -> "General electrical failure"
        0x2 -> "General signal failure"
        0x3 -> "FM / PWM failure"
        0x4 -> "System internal failure"
        0x5 -> "System programming failure"
        0x6 -> "Algorithm-based failure"
        0x7 -> "Mechanical failure"
        0x8 -> "Bus signal / message failure"
        0x9 -> "Component failure"
        else -> "Manufacturer-specific failure type"
    }

    fun statusBits(s: Int): List<String> = buildList {
        if (s and 0x01 != 0) add("failing now")
        if (s and 0x02 != 0) add("failed this drive cycle")
        if (s and 0x04 != 0) add("pending")
        if (s and 0x08 != 0) add("confirmed")
        if (s and 0x20 != 0) add("failed since last clear")
        if (s and 0x80 != 0) add("warning light requested")
    }

    private val FTB = mapOf(
        0x00 to "No sub-type information", 0x01 to "General electrical failure", 0x02 to "General signal failure",
        0x04 to "System internal failure", 0x05 to "System programming failure", 0x08 to "Bus signal/message failure",
        0x11 to "Circuit short to ground", 0x12 to "Circuit short to battery", 0x13 to "Circuit open",
        0x14 to "Circuit short to ground or open", 0x15 to "Circuit short to battery or open",
        0x16 to "Circuit voltage below threshold", 0x17 to "Circuit voltage above threshold",
        0x18 to "Circuit current below threshold", 0x19 to "Circuit current above threshold",
        0x1A to "Circuit resistance below threshold", 0x1B to "Circuit resistance above threshold",
        0x1C to "Circuit voltage out of range", 0x1D to "Circuit current out of range", 0x1E to "Circuit resistance out of range",
        0x1F to "Circuit intermittent", 0x21 to "Signal amplitude < minimum", 0x22 to "Signal amplitude > maximum",
        0x23 to "Signal stuck low", 0x24 to "Signal stuck high", 0x25 to "Signal shape/waveform failure",
        0x26 to "Signal rate of change below threshold", 0x27 to "Signal rate of change above threshold",
        0x28 to "Signal bias level out of range", 0x29 to "Signal invalid", 0x2F to "Signal erratic",
        0x31 to "No signal", 0x36 to "Signal frequency too low", 0x37 to "Signal frequency too high",
        0x41 to "General checksum failure", 0x42 to "General memory failure", 0x44 to "Data memory failure",
        0x45 to "Program memory failure", 0x46 to "Calibration/parameter memory failure", 0x47 to "Watchdog/safety failure",
        0x48 to "Supervision software failure", 0x49 to "Internal electronic failure", 0x4A to "Incorrect component installed",
        0x4B to "Over temperature", 0x51 to "Not programmed", 0x52 to "Not activated", 0x53 to "Deactivated",
        0x54 to "Missing calibration", 0x55 to "Not configured", 0x56 to "Invalid/incompatible configuration",
        0x61 to "Signal calculation failure", 0x62 to "Signal compare failure", 0x63 to "Circuit/component protection time-out",
        0x64 to "Signal plausibility failure", 0x67 to "Signal incorrect after event", 0x68 to "Event information",
        0x71 to "Actuator stuck", 0x72 to "Actuator stuck open", 0x73 to "Actuator stuck closed", 0x74 to "Actuator slipping",
        0x75 to "Emergency position not reachable", 0x76 to "Wrong mounting position", 0x77 to "Commanded position not reachable",
        0x78 to "Alignment or adjustment incorrect", 0x79 to "Mechanical linkage failure", 0x7A to "Fluid leak or seal failure",
        0x7B to "Low fluid level", 0x81 to "Invalid serial data received", 0x82 to "Alive/sequence counter incorrect",
        0x83 to "Message protection value incorrect", 0x84 to "Signal below allowable range", 0x85 to "Signal above allowable range",
        0x86 to "Signal invalid", 0x87 to "Missing message", 0x88 to "Bus off", 0x8F to "Erratic",
        0x91 to "Parametric", 0x92 to "Performance or incorrect operation", 0x93 to "No operation",
        0x94 to "Unexpected operation", 0x95 to "Incorrect assembly", 0x96 to "Component internal failure",
        0x97 to "Component obstructed or blocked", 0x98 to "Component over temperature",
    )

    private fun put(code: String, text: String) { table[code] = text }

    init {
        // ---- generated families
        val o2 = listOf("Circuit Malfunction", "Circuit Low Voltage", "Circuit High Voltage", "Circuit Slow Response", "Circuit No Activity Detected", "Heater Circuit Malfunction")
        val o2Base = listOf(0x130 to "Bank 1 Sensor 1", 0x136 to "Bank 1 Sensor 2", 0x142 to "Bank 1 Sensor 3", 0x150 to "Bank 2 Sensor 1", 0x156 to "Bank 2 Sensor 2", 0x162 to "Bank 2 Sensor 3")
        for ((base, where) in o2Base) o2.forEachIndexed { i, s -> put("P%04X".format(base + i), "O2 Sensor $s ($where)") }
        for (c in 1..12) {
            put("P02" + "%02d".format(c), "Injector Circuit Malfunction – Cylinder $c")
            put("P03" + "%02d".format(c), "Cylinder $c Misfire Detected")
        }
        for (c in 1..12) put("P03" + (50 + c).toString(), "Ignition Coil ${('A' + c - 1)} Primary/Secondary Circuit Malfunction")
        val gears = listOf("1", "2", "3", "4", "5", "6", "7", "8")
        put("P0730", "Incorrect Gear Ratio")
        gears.take(7).forEachIndexed { i, g -> put("P073${i + 1}", "Gear $g Incorrect Ratio") }
        val sol = listOf("A" to 750, "B" to 755, "C" to 760, "D" to 765, "E" to 770)
        val solS = listOf("Malfunction", "Performance or Stuck Off", "Stuck On", "Electrical", "Intermittent")
        for ((l, b) in sol) solS.forEachIndexed { i, s -> put("P0${b + i}", "Shift Solenoid $l $s") }

        // ---- hand-picked common generic powertrain codes
        listOf(
            "P0010" to "Camshaft Position Actuator Circuit (Bank 1)", "P0011" to "Camshaft Timing Over-Advanced (Bank 1)",
            "P0012" to "Camshaft Timing Over-Retarded (Bank 1)", "P0013" to "Exhaust Camshaft Actuator Circuit (Bank 1)",
            "P0014" to "Exhaust Camshaft Timing Over-Advanced (Bank 1)", "P0016" to "Crankshaft/Camshaft Position Correlation (Bank 1 Sensor A)",
            "P0017" to "Crankshaft/Camshaft Position Correlation (Bank 1 Sensor B)", "P0018" to "Crankshaft/Camshaft Position Correlation (Bank 2 Sensor A)",
            "P0020" to "Camshaft Position Actuator Circuit (Bank 2)", "P0021" to "Camshaft Timing Over-Advanced (Bank 2)",
            "P0022" to "Camshaft Timing Over-Retarded (Bank 2)", "P0030" to "HO2S Heater Control Circuit (Bank 1 Sensor 1)",
            "P0036" to "HO2S Heater Control Circuit (Bank 1 Sensor 2)", "P0050" to "HO2S Heater Control Circuit (Bank 2 Sensor 1)",
            "P0068" to "MAP/MAF – Throttle Position Correlation", "P0087" to "Fuel Rail/System Pressure Too Low",
            "P0088" to "Fuel Rail/System Pressure Too High", "P0089" to "Fuel Pressure Regulator Performance",
            "P0100" to "Mass Air Flow Circuit Malfunction", "P0101" to "Mass Air Flow Circuit Range/Performance",
            "P0102" to "Mass Air Flow Circuit Low Input", "P0103" to "Mass Air Flow Circuit High Input",
            "P0105" to "MAP/Barometric Pressure Circuit Malfunction", "P0106" to "MAP/Barometric Pressure Range/Performance",
            "P0107" to "MAP/Barometric Pressure Circuit Low Input", "P0108" to "MAP/Barometric Pressure Circuit High Input",
            "P0110" to "Intake Air Temperature Circuit Malfunction", "P0112" to "Intake Air Temperature Circuit Low Input",
            "P0113" to "Intake Air Temperature Circuit High Input", "P0115" to "Engine Coolant Temperature Circuit Malfunction",
            "P0116" to "Engine Coolant Temperature Range/Performance", "P0117" to "Engine Coolant Temperature Circuit Low Input",
            "P0118" to "Engine Coolant Temperature Circuit High Input", "P0120" to "Throttle Position Sensor A Circuit Malfunction",
            "P0121" to "Throttle Position Sensor A Range/Performance", "P0122" to "Throttle Position Sensor A Circuit Low Input",
            "P0123" to "Throttle Position Sensor A Circuit High Input", "P0125" to "Insufficient Coolant Temp for Closed Loop",
            "P0128" to "Coolant Thermostat (Below Regulating Temperature)", "P0171" to "System Too Lean (Bank 1)",
            "P0172" to "System Too Rich (Bank 1)", "P0174" to "System Too Lean (Bank 2)", "P0175" to "System Too Rich (Bank 2)",
            "P0181" to "Fuel Temperature Sensor A Range/Performance", "P0191" to "Fuel Rail Pressure Sensor Range/Performance",
            "P0192" to "Fuel Rail Pressure Sensor Circuit Low", "P0193" to "Fuel Rail Pressure Sensor Circuit High",
            "P0217" to "Engine Overtemperature Condition", "P0219" to "Engine Overspeed Condition",
            "P0220" to "Throttle Position Sensor B Circuit Malfunction", "P0221" to "Throttle Position Sensor B Range/Performance",
            "P0222" to "Throttle Position Sensor B Circuit Low", "P0223" to "Throttle Position Sensor B Circuit High",
            "P0230" to "Fuel Pump Primary Circuit Malfunction", "P0234" to "Turbo/Supercharger Overboost Condition",
            "P0299" to "Turbo/Supercharger Underboost", "P0300" to "Random/Multiple Cylinder Misfire Detected",
            "P0313" to "Misfire Detected with Low Fuel", "P0316" to "Misfire Detected on Startup (First 1000 Revolutions)",
            "P0325" to "Knock Sensor 1 Circuit Malfunction (Bank 1)", "P0326" to "Knock Sensor 1 Range/Performance (Bank 1)",
            "P0327" to "Knock Sensor 1 Circuit Low (Bank 1)", "P0328" to "Knock Sensor 1 Circuit High (Bank 1)",
            "P0330" to "Knock Sensor 2 Circuit Malfunction (Bank 2)", "P0332" to "Knock Sensor 2 Circuit Low (Bank 2)",
            "P0335" to "Crankshaft Position Sensor A Circuit Malfunction", "P0336" to "Crankshaft Position Sensor A Range/Performance",
            "P0339" to "Crankshaft Position Sensor A Circuit Intermittent", "P0340" to "Camshaft Position Sensor A Circuit (Bank 1)",
            "P0341" to "Camshaft Position Sensor A Range/Performance (Bank 1)", "P0344" to "Camshaft Position Sensor A Intermittent (Bank 1)",
            "P0345" to "Camshaft Position Sensor A Circuit (Bank 2)", "P0365" to "Camshaft Position Sensor B Circuit (Bank 1)",
            "P0400" to "EGR Flow Malfunction", "P0401" to "EGR Flow Insufficient Detected", "P0402" to "EGR Flow Excessive Detected",
            "P0403" to "EGR Circuit Malfunction", "P0404" to "EGR Circuit Range/Performance", "P0405" to "EGR Sensor A Circuit Low",
            "P0410" to "Secondary Air Injection System Malfunction", "P0411" to "Secondary Air Injection Incorrect Flow",
            "P0420" to "Catalyst System Efficiency Below Threshold (Bank 1)", "P0421" to "Warm Up Catalyst Efficiency Below Threshold (Bank 1)",
            "P0430" to "Catalyst System Efficiency Below Threshold (Bank 2)", "P0431" to "Warm Up Catalyst Efficiency Below Threshold (Bank 2)",
            "P0440" to "EVAP System Malfunction", "P0441" to "EVAP System Incorrect Purge Flow", "P0442" to "EVAP System Small Leak Detected",
            "P0443" to "EVAP Purge Control Valve Circuit", "P0446" to "EVAP Vent Control Circuit", "P0449" to "EVAP Vent Valve/Solenoid Circuit",
            "P0451" to "EVAP Pressure Sensor Range/Performance", "P0452" to "EVAP Pressure Sensor Low Input", "P0453" to "EVAP Pressure Sensor High Input",
            "P0455" to "EVAP System Large Leak Detected (check gas cap)", "P0456" to "EVAP System Very Small Leak Detected",
            "P0457" to "EVAP System Leak Detected (Fuel Cap Loose/Off)", "P0460" to "Fuel Level Sensor Circuit Malfunction",
            "P0461" to "Fuel Level Sensor Range/Performance", "P0462" to "Fuel Level Sensor Circuit Low", "P0463" to "Fuel Level Sensor Circuit High",
            "P0480" to "Cooling Fan 1 Control Circuit", "P0481" to "Cooling Fan 2 Control Circuit", "P0491" to "Secondary Air Injection (Bank 1)",
            "P0496" to "EVAP High Purge Flow", "P0497" to "EVAP Low Purge Flow", "P0500" to "Vehicle Speed Sensor Malfunction",
            "P0501" to "Vehicle Speed Sensor Range/Performance", "P0502" to "Vehicle Speed Sensor Low Input", "P0503" to "Vehicle Speed Sensor Intermittent/Erratic",
            "P0505" to "Idle Control System Malfunction", "P0506" to "Idle Control System RPM Lower Than Expected", "P0507" to "Idle Control System RPM Higher Than Expected",
            "P0520" to "Engine Oil Pressure Sensor/Switch Circuit", "P0521" to "Engine Oil Pressure Sensor Range/Performance",
            "P0522" to "Engine Oil Pressure Sensor Low Voltage", "P0523" to "Engine Oil Pressure Sensor High Voltage",
            "P0530" to "A/C Refrigerant Pressure Sensor Circuit", "P0532" to "A/C Refrigerant Pressure Sensor Low", "P0533" to "A/C Refrigerant Pressure Sensor High",
            "P0560" to "System Voltage Malfunction", "P0562" to "System Voltage Low", "P0563" to "System Voltage High",
            "P0571" to "Brake Switch A Circuit", "P0600" to "Serial Communication Link Malfunction", "P0601" to "Internal Control Module Memory Checksum Error",
            "P0602" to "Control Module Programming Error", "P0603" to "Internal Control Module Keep Alive Memory (KAM) Error",
            "P0604" to "Internal Control Module RAM Error", "P0605" to "Internal Control Module ROM Error", "P0606" to "Control Module Processor Fault",
            "P0607" to "Control Module Performance", "P0620" to "Generator Control Circuit", "P0621" to "Generator Lamp Control Circuit",
            "P0622" to "Generator Field Control Circuit", "P0627" to "Fuel Pump Control Circuit Open", "P0641" to "Sensor Reference Voltage A Circuit Open",
            "P0651" to "Sensor Reference Voltage B Circuit Open", "P0700" to "Transmission Control System Malfunction (check TCM codes)",
            "P0705" to "Transmission Range Sensor Circuit (PRNDL)", "P0706" to "Transmission Range Sensor Range/Performance",
            "P0710" to "Transmission Fluid Temperature Sensor Circuit", "P0711" to "Transmission Fluid Temperature Sensor Range/Performance",
            "P0715" to "Input/Turbine Speed Sensor Circuit", "P0717" to "Input/Turbine Speed Sensor No Signal",
            "P0720" to "Output Speed Sensor Circuit", "P0722" to "Output Speed Sensor No Signal",
            "P0740" to "Torque Converter Clutch Circuit Malfunction", "P0741" to "Torque Converter Clutch Performance or Stuck Off",
            "P0742" to "Torque Converter Clutch Stuck On", "P0743" to "Torque Converter Clutch Electrical",
            "P0868" to "Transmission Fluid Pressure Low", "P2096" to "Post Catalyst Fuel Trim Too Lean (Bank 1)",
            "P2097" to "Post Catalyst Fuel Trim Too Rich (Bank 1)", "P2098" to "Post Catalyst Fuel Trim Too Lean (Bank 2)",
            "P2099" to "Post Catalyst Fuel Trim Too Rich (Bank 2)", "P2101" to "Throttle Actuator Control Motor Circuit Range/Performance",
            "P2111" to "Throttle Actuator Control System – Stuck Open", "P2112" to "Throttle Actuator Control System – Stuck Closed",
            "P2135" to "Throttle/Pedal Position Sensor A/B Voltage Correlation", "P2138" to "Throttle/Pedal Position Sensor D/E Voltage Correlation",
            "P2181" to "Cooling System Performance", "P2187" to "System Too Lean at Idle (Bank 1)", "P2188" to "System Too Rich at Idle (Bank 1)",
            "P2189" to "System Too Lean at Idle (Bank 2)", "P2195" to "O2 Sensor Signal Stuck Lean (Bank 1 Sensor 1)",
            "P2196" to "O2 Sensor Signal Stuck Rich (Bank 1 Sensor 1)", "P2197" to "O2 Sensor Signal Stuck Lean (Bank 2 Sensor 1)",
            "P2198" to "O2 Sensor Signal Stuck Rich (Bank 2 Sensor 1)", "P2270" to "O2 Sensor Signal Stuck Lean (Bank 1 Sensor 2)",
            "P2271" to "O2 Sensor Signal Stuck Rich (Bank 1 Sensor 2)", "P2272" to "O2 Sensor Signal Stuck Lean (Bank 2 Sensor 2)",
            "P2273" to "O2 Sensor Signal Stuck Rich (Bank 2 Sensor 2)", "P2263" to "Turbo/Supercharger Boost System Performance",
            "P2463" to "Diesel Particulate Filter – Soot Accumulation", "P20EE" to "SCR NOx Catalyst Efficiency Below Threshold (Bank 1)",
            "P0A80" to "Replace Hybrid Battery Pack",
            // network
            "U0001" to "High Speed CAN Communication Bus", "U0073" to "Control Module Communication Bus A Off",
            "U0100" to "Lost Communication With ECM/PCM A", "U0101" to "Lost Communication With TCM",
            "U0102" to "Lost Communication With Transfer Case Module", "U0121" to "Lost Communication With ABS Module",
            "U0131" to "Lost Communication With Power Steering Module", "U0140" to "Lost Communication With Body Control Module",
            "U0151" to "Lost Communication With Restraints (Airbag) Module", "U0155" to "Lost Communication With Instrument Cluster",
            "U0164" to "Lost Communication With HVAC Module", "U0184" to "Lost Communication With Radio",
            "U0401" to "Invalid Data Received From ECM/PCM A", "U0415" to "Invalid Data Received From ABS Module",
            "U3000" to "Control Module (internal)", "U3003" to "Battery Voltage",
        ).forEach { (k, v) -> put(k, v) }
    }
}
