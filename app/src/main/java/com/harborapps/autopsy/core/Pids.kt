package com.harborapps.autopsy.core

enum class PidUnit(val metric: String, val imperial: String) {
    NONE("", ""), PERCENT("%", "%"), CELSIUS("°C", "°F"), KPA("kPa", "psi"), RPM("rpm", "rpm"),
    KMH("km/h", "mph"), DEG("°", "°"), GS("g/s", "lb/min"), SEC("s", "s"), KM("km", "mi"), VOLT("V", "V"),
    RATIO("λ", "λ"), LPH("L/h", "gal/h"), NM("Nm", "lb·ft"), MIN("min", "min"), PA("Pa", "inH₂O"), MA("mA", "mA");

    fun convert(v: Double, imperial: Boolean): Double = if (!imperial) v else when (this) {
        CELSIUS -> v * 9 / 5 + 32
        KPA -> v * 0.1450377
        KMH, KM -> v * 0.6213712
        GS -> v * 0.1322774
        LPH -> v * 0.2641720
        NM -> v * 0.7375621
        PA -> v * 0.0040146
        else -> v
    }

    fun label(imperial: Boolean) = if (imperial) this.imperial else metric
}

/** A Mode 01 parameter. [bytes] = data length, [decode] gets the data bytes as unsigned ints. */
class Pid(
    val id: Int,
    val name: String,
    val unit: PidUnit,
    val bytes: Int,
    val min: Double = 0.0,
    val max: Double = 100.0,
    val decode: (IntArray) -> Double,
) {
    val key get() = "01" + id.hex2()
}

object Pids {
    private fun ab(d: IntArray) = d[0] * 256.0 + d[1]

    val all: List<Pid> = listOf(
        Pid(0x04, "Calculated engine load", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x05, "Coolant temperature", PidUnit.CELSIUS, 1, -40.0, 130.0) { it[0] - 40.0 },
        Pid(0x06, "Short term fuel trim B1", PidUnit.PERCENT, 1, -25.0, 25.0) { (it[0] - 128) * 100.0 / 128 },
        Pid(0x07, "Long term fuel trim B1", PidUnit.PERCENT, 1, -25.0, 25.0) { (it[0] - 128) * 100.0 / 128 },
        Pid(0x08, "Short term fuel trim B2", PidUnit.PERCENT, 1, -25.0, 25.0) { (it[0] - 128) * 100.0 / 128 },
        Pid(0x09, "Long term fuel trim B2", PidUnit.PERCENT, 1, -25.0, 25.0) { (it[0] - 128) * 100.0 / 128 },
        Pid(0x0A, "Fuel pressure", PidUnit.KPA, 1, 0.0, 765.0) { it[0] * 3.0 },
        Pid(0x0B, "Intake manifold pressure", PidUnit.KPA, 1, 0.0, 255.0) { it[0].toDouble() },
        Pid(0x0C, "Engine RPM", PidUnit.RPM, 2, 0.0, 8000.0) { ab(it) / 4 },
        Pid(0x0D, "Vehicle speed", PidUnit.KMH, 1, 0.0, 200.0) { it[0].toDouble() },
        Pid(0x0E, "Timing advance", PidUnit.DEG, 1, -64.0, 64.0) { it[0] / 2.0 - 64 },
        Pid(0x0F, "Intake air temperature", PidUnit.CELSIUS, 1, -40.0, 100.0) { it[0] - 40.0 },
        Pid(0x10, "MAF air flow", PidUnit.GS, 2, 0.0, 300.0) { ab(it) / 100 },
        Pid(0x11, "Throttle position", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x14, "O2 B1S1 voltage", PidUnit.VOLT, 2, 0.0, 1.275) { it[0] / 200.0 },
        Pid(0x15, "O2 B1S2 voltage", PidUnit.VOLT, 2, 0.0, 1.275) { it[0] / 200.0 },
        Pid(0x16, "O2 B1S3 voltage", PidUnit.VOLT, 2, 0.0, 1.275) { it[0] / 200.0 },
        Pid(0x18, "O2 B2S1 voltage", PidUnit.VOLT, 2, 0.0, 1.275) { it[0] / 200.0 },
        Pid(0x19, "O2 B2S2 voltage", PidUnit.VOLT, 2, 0.0, 1.275) { it[0] / 200.0 },
        Pid(0x1F, "Run time since start", PidUnit.SEC, 2, 0.0, 65535.0) { ab(it) },
        Pid(0x21, "Distance with MIL on", PidUnit.KM, 2, 0.0, 65535.0) { ab(it) },
        Pid(0x22, "Fuel rail pressure (rel. vacuum)", PidUnit.KPA, 2, 0.0, 5177.0) { ab(it) * 0.079 },
        Pid(0x23, "Fuel rail gauge pressure", PidUnit.KPA, 2, 0.0, 655350.0) { ab(it) * 10 },
        Pid(0x24, "O2 B1S1 lambda", PidUnit.RATIO, 4, 0.0, 2.0) { ab(it) * 2 / 65536 },
        Pid(0x2C, "Commanded EGR", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x2D, "EGR error", PidUnit.PERCENT, 1, -100.0, 100.0) { (it[0] - 128) * 100.0 / 128 },
        Pid(0x2E, "Commanded EVAP purge", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x2F, "Fuel tank level", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x30, "Warm-ups since codes cleared", PidUnit.NONE, 1, 0.0, 255.0) { it[0].toDouble() },
        Pid(0x31, "Distance since codes cleared", PidUnit.KM, 2, 0.0, 65535.0) { ab(it) },
        Pid(0x32, "EVAP vapor pressure", PidUnit.PA, 2, -8192.0, 8192.0) { (((it[0] shl 8) or it[1]).toShort()) / 4.0 },
        Pid(0x33, "Barometric pressure", PidUnit.KPA, 1, 0.0, 255.0) { it[0].toDouble() },
        Pid(0x3C, "Catalyst temp B1S1", PidUnit.CELSIUS, 2, -40.0, 1000.0) { ab(it) / 10 - 40 },
        Pid(0x3D, "Catalyst temp B2S1", PidUnit.CELSIUS, 2, -40.0, 1000.0) { ab(it) / 10 - 40 },
        Pid(0x3E, "Catalyst temp B1S2", PidUnit.CELSIUS, 2, -40.0, 1000.0) { ab(it) / 10 - 40 },
        Pid(0x42, "Control module voltage", PidUnit.VOLT, 2, 0.0, 16.0) { ab(it) / 1000 },
        Pid(0x43, "Absolute load", PidUnit.PERCENT, 2, 0.0, 400.0) { ab(it) * 100 / 255 },
        Pid(0x44, "Commanded air-fuel ratio", PidUnit.RATIO, 2, 0.0, 2.0) { ab(it) * 2 / 65536 },
        Pid(0x45, "Relative throttle position", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x46, "Ambient air temperature", PidUnit.CELSIUS, 1, -40.0, 60.0) { it[0] - 40.0 },
        Pid(0x47, "Absolute throttle position B", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x49, "Accelerator pedal position D", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x4A, "Accelerator pedal position E", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x4C, "Commanded throttle actuator", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x4D, "Time run with MIL on", PidUnit.MIN, 2, 0.0, 65535.0) { ab(it) },
        Pid(0x4E, "Time since codes cleared", PidUnit.MIN, 2, 0.0, 65535.0) { ab(it) },
        Pid(0x52, "Ethanol fuel %", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x59, "Fuel rail absolute pressure", PidUnit.KPA, 2, 0.0, 655350.0) { ab(it) * 10 },
        Pid(0x5A, "Relative accelerator pedal", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x5B, "Hybrid battery remaining", PidUnit.PERCENT, 1) { it[0] * 100.0 / 255 },
        Pid(0x5C, "Engine oil temperature", PidUnit.CELSIUS, 1, -40.0, 160.0) { it[0] - 40.0 },
        Pid(0x5D, "Fuel injection timing", PidUnit.DEG, 2, -210.0, 302.0) { ab(it) / 128 - 210 },
        Pid(0x5E, "Engine fuel rate", PidUnit.LPH, 2, 0.0, 100.0) { ab(it) / 20 },
        Pid(0x61, "Driver demand torque", PidUnit.PERCENT, 1, -125.0, 130.0) { it[0] - 125.0 },
        Pid(0x62, "Actual engine torque", PidUnit.PERCENT, 1, -125.0, 130.0) { it[0] - 125.0 },
        Pid(0x63, "Engine reference torque", PidUnit.NM, 2, 0.0, 65535.0) { ab(it) },
        Pid(0xA6, "Odometer", PidUnit.KM, 4, 0.0, 999999.0) { ((it[0].toLong() shl 24) or (it[1].toLong() shl 16) or (it[2].toLong() shl 8) or it[3].toLong()) / 10.0 },
    )

    val byId = all.associateBy { it.id }

    /** Bitmap of supported PIDs from responses to 01 00/20/40/... (union over ECUs). */
    fun parseSupport(base: Int, data: ByteArray): Set<Int> {
        val out = HashSet<Int>()
        for (i in 0 until 32) {
            val byte = data.getOrNull(i / 8)?.u() ?: 0
            if (byte and (0x80 shr (i % 8)) != 0) out += base + i + 1
        }
        return out
    }
}

/** Readiness monitors from Mode 01 PID 01. */
data class MonitorStatus(
    val milOn: Boolean,
    val dtcCount: Int,
    val compressionIgnition: Boolean,
    val monitors: List<Monitor>,
) {
    data class Monitor(val name: String, val available: Boolean, val complete: Boolean)

    companion object {
        fun parse(d: ByteArray): MonitorStatus? {
            if (d.size < 4) return null
            val a = d[0].u(); val b = d[1].u(); val c = d[2].u(); val e = d[3].u()
            val diesel = b and 0x08 != 0
            val mons = ArrayList<Monitor>()
            mons += Monitor("Misfire", b and 0x01 != 0, b and 0x10 == 0)
            mons += Monitor("Fuel system", b and 0x02 != 0, b and 0x20 == 0)
            mons += Monitor("Components", b and 0x04 != 0, b and 0x40 == 0)
            val names = if (!diesel) listOf("Catalyst", "Heated catalyst", "EVAP system", "Secondary air", "A/C refrigerant", "O2 sensor", "O2 sensor heater", "EGR/VVT")
            else listOf("NMHC catalyst", "NOx/SCR", "—", "Boost pressure", "—", "Exhaust gas sensor", "PM filter", "EGR/VVT")
            for (i in 0 until 8) {
                if (names[i] == "—") continue
                mons += Monitor(names[i], c and (1 shl i) != 0, e and (1 shl i) == 0)
            }
            return MonitorStatus(a and 0x80 != 0, a and 0x7F, diesel, mons)
        }
    }
}
