package com.harborapps.autopsy.core

/** A module found on the vehicle. */
class Module(
    val address: CanAddress,
    var name: String,
    val bus: Elm327.Bus = Elm327.Bus.HS_CAN,
) {
    var partNumber: String? = null
    var software: String? = null
    var protocol: String = "UDS"
    var dtcs: List<Dtc> = emptyList()
    /** Why [dtcs] can't be trusted, or null once the codes were really read. Starts set, so an unread module never looks healthy. */
    var error: String? = NOT_READ
    var clearResult: String? = null
    val key get() = address.label + bus.name

    companion object { const val NOT_READ = "not read – the scan was stopped first" }
}

/**
 * Well-known module addresses. Discovery never depends on these tables (we sweep the ID
 * range and ask each module for its name), they only make quick scans fast and labels nice.
 */
object KnownModules {
    data class Entry(val tx: Long, val rx: Long, val name: String, val bits29: Boolean = false, val txExt: Int? = null, val rxExt: Int? = null)

    private fun std(tx: Int, name: String) = Entry(tx.toLong(), tx.toLong() + 8, name)

    private val universal = listOf(
        std(0x7E0, "Engine / Powertrain (ECM/PCM)"), std(0x7E1, "Transmission (TCM)"), std(0x7E2, "Emissions module #3"),
        std(0x7E3, "Emissions module #4"), std(0x7E4, "Emissions module #5"), std(0x7E5, "Emissions module #6"),
        std(0x7E6, "Emissions module #7"), std(0x7E7, "Emissions module #8"),
    )

    private val byMake: Map<Make, List<Entry>> = mapOf(
        Make.FORD to listOf(
            std(0x760, "ABS"), std(0x737, "Restraints (RCM / airbag)"), std(0x726, "Body control (BCM)"),
            std(0x720, "Instrument cluster (IPC)"), std(0x730, "Power steering (PSCM)"), std(0x716, "Gateway (GWM)"),
            std(0x7D0, "SYNC (APIM)"), std(0x727, "Audio (ACM)"), std(0x733, "Climate (HVAC)"), std(0x706, "Front camera (IPMA)"),
            std(0x764, "Cruise radar (CCM)"), std(0x724, "Steering column (SCCM)"), std(0x754, "Telematics (TCU)"),
            std(0x740, "Driver door (DDM)"), std(0x741, "Passenger door (PDM)"), std(0x7E2, "Hybrid / transfer module"),
        ),
        Make.TOYOTA to listOf(
            std(0x7B0, "ABS / VSC"), std(0x780, "Airbag (SRS)"), std(0x7C0, "Combination meter"), std(0x7A1, "Power steering (EPS)"),
            std(0x7C4, "Air conditioning"), std(0x7D0, "Navigation / multimedia"), std(0x781, "Occupant classification"),
            std(0x790, "Driver assist"), std(0x7B2, "Tire pressure"),
            Entry(0x750, 0x758, "Main body ECU", txExt = 0x40, rxExt = 0x40),
            Entry(0x750, 0x758, "Smart key / immobiliser", txExt = 0xB5, rxExt = 0xB5),
            Entry(0x750, 0x758, "Gateway", txExt = 0x5F, rxExt = 0x5F),
        ),
        Make.HYUNDAI_KIA to listOf(
            std(0x7D1, "ABS / ESC"), std(0x7D2, "Airbag (SRS)"), std(0x7A0, "Body control (BCM)"), std(0x7C6, "Instrument cluster"),
            std(0x7D4, "Power steering (MDPS)"), std(0x7B3, "Climate"), std(0x7A5, "Smart key"), std(0x7C4, "Lane keep camera"),
        ),
        Make.NISSAN to listOf(
            Entry(0x740, 0x760, "ABS"), Entry(0x743, 0x763, "Instrument cluster"), Entry(0x745, 0x765, "Body control (BCM)"),
            Entry(0x752, 0x772, "Airbag"), Entry(0x742, 0x762, "Power steering"), Entry(0x744, 0x764, "HVAC"),
        ),
        Make.VAG to listOf(
            Entry(0x7E1, 0x7E9, "Transmission"), Entry(0x713, 0x77D, "Brakes (ABS)"), Entry(0x714, 0x77E, "Instrument cluster"),
            Entry(0x715, 0x77F, "Airbag"), Entry(0x710, 0x77A, "Gateway"), Entry(0x70E, 0x778, "Central electronics"),
            Entry(0x712, 0x77C, "Power steering"), Entry(0x746, 0x7B0, "Climate"), Entry(0x773, 0x7DD, "Infotainment"),
        ),
        Make.BMW to listOf(0x12 to "Engine (DME)", 0x18 to "Transmission (EGS)", 0x29 to "Stability (DSC)", 0x01 to "Airbag (ACSM)",
            0x60 to "Cluster (KOMBI)", 0x40 to "Body / keys (CAS/FEM)", 0x10 to "Gateway (ZGW)", 0x30 to "Steering (EPS)",
            0x63 to "Head unit", 0x72 to "Footwell (FRM)", 0x78 to "Climate (IHKA)", 0x56 to "Driver assist")
            .map { (a, n) -> Entry(0x6F1, 0x600L + a, n, txExt = a, rxExt = 0xF1) },
    )

    fun quickList(make: Make): List<Entry> = universal + (byMake[make] ?: emptyList())

    fun nameFor(make: Make, addr: CanAddress): String? =
        (byMake[make].orEmpty() + universal).firstOrNull { it.tx == addr.tx && it.txExt == addr.txExt && it.bits29 == addr.bits29 }?.name

    fun genericName(addr: CanAddress): String =
        if (addr.bits29) "Module 0x%02X (29-bit)".format((addr.tx shr 8) and 0xFF)
        else "Module 0x%03X".format(addr.tx) + (addr.txExt?.let { "/" + it.hex2() } ?: "")
}
