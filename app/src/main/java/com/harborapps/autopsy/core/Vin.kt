package com.harborapps.autopsy.core

data class VehicleId(val vin: String, val make: String?, val year: Int?) {
    val family: Make get() = Make.of(make)

    /** FCA's Secure Gateway (2018+): reading works, clearing/writing needs an AutoAuth-unlocked tool. */
    val hasSecurityGateway: Boolean get() = family == Make.FCA && (year ?: 0) >= 2018

    val display: String get() = listOfNotNull(year?.toString(), make).joinToString(" ").ifEmpty { "Unknown vehicle" }
}

enum class Make { FORD, GM, FCA, TOYOTA, HONDA, NISSAN, HYUNDAI_KIA, VAG, BMW, MERCEDES, SUBARU, MAZDA, VOLVO, TESLA, OTHER;
    companion object {
        fun of(make: String?): Make = when (make) {
            "Ford", "Lincoln", "Mercury" -> FORD
            "Chevrolet", "GMC", "Cadillac", "Buick", "Pontiac", "Saturn", "Hummer", "Oldsmobile" -> GM
            "Chrysler", "Dodge", "Jeep", "Ram", "Fiat", "Alfa Romeo" -> FCA
            "Toyota", "Lexus", "Scion" -> TOYOTA
            "Honda", "Acura" -> HONDA
            "Nissan", "Infiniti" -> NISSAN
            "Hyundai", "Kia", "Genesis" -> HYUNDAI_KIA
            "Volkswagen", "Audi", "Porsche", "Skoda", "Seat" -> VAG
            "BMW", "Mini" -> BMW
            "Mercedes-Benz" -> MERCEDES
            "Subaru" -> SUBARU
            "Mazda" -> MAZDA
            "Volvo" -> VOLVO
            "Tesla" -> TESLA
            else -> OTHER
        }
    }
}

object Vin {
    private val WMI = mapOf(
        "1FA" to "Ford", "1FB" to "Ford", "1FC" to "Ford", "1FD" to "Ford", "1FM" to "Ford", "1FT" to "Ford", "1FU" to "Freightliner",
        "2FA" to "Ford", "2FM" to "Ford", "2FT" to "Ford", "3FA" to "Ford", "3FT" to "Ford", "3FM" to "Ford", "1ZV" to "Ford", "NM0" to "Ford",
        "1LN" to "Lincoln", "5LM" to "Lincoln", "2LM" to "Lincoln", "3LN" to "Lincoln", "1ME" to "Mercury", "2ME" to "Mercury",
        "1G1" to "Chevrolet", "1GC" to "Chevrolet", "1GB" to "Chevrolet", "1GN" to "Chevrolet", "2G1" to "Chevrolet", "2GN" to "Chevrolet",
        "3G1" to "Chevrolet", "3GC" to "Chevrolet", "3GN" to "Chevrolet", "KL7" to "Chevrolet", "KL8" to "Chevrolet", "1GT" to "GMC",
        "2GT" to "GMC", "3GT" to "GMC", "1GK" to "GMC", "1GD" to "GMC", "1G6" to "Cadillac", "1GY" to "Cadillac", "1G4" to "Buick",
        "2G4" to "Buick", "KL4" to "Buick", "1G2" to "Pontiac", "1G8" to "Saturn", "5GR" to "Hummer", "5GT" to "Hummer", "1G3" to "Oldsmobile",
        "1C3" to "Chrysler", "2C3" to "Chrysler", "2C4" to "Chrysler", "1C4" to "Jeep", "1J4" to "Jeep", "1J8" to "Jeep", "3C4" to "Chrysler",
        "1B3" to "Dodge", "1B4" to "Dodge", "1B7" to "Dodge", "1D3" to "Dodge", "1D4" to "Dodge", "1D7" to "Dodge", "2B3" to "Dodge",
        "2D3" to "Dodge", "2D4" to "Dodge", "3D3" to "Dodge", "3D7" to "Dodge", "1C6" to "Ram", "3C6" to "Ram", "3C7" to "Ram", "2C7" to "Ram",
        "ZFA" to "Fiat", "3C3" to "Fiat", "ZAR" to "Alfa Romeo", "ZAM" to "Maserati", "ZFF" to "Ferrari",
        "JT2" to "Toyota", "JT3" to "Toyota", "JT4" to "Toyota", "JTD" to "Toyota", "JTE" to "Toyota", "JTK" to "Scion", "JTL" to "Scion",
        "JTM" to "Toyota", "JTN" to "Toyota", "4T1" to "Toyota", "4T3" to "Toyota", "4T4" to "Toyota", "5TD" to "Toyota", "5TE" to "Toyota",
        "5TF" to "Toyota", "5TB" to "Toyota", "2T1" to "Toyota", "2T3" to "Toyota", "3TM" to "Toyota", "3TY" to "Toyota",
        "JTH" to "Lexus", "JTJ" to "Lexus", "2T2" to "Lexus", "58A" to "Lexus",
        "JHM" to "Honda", "1HG" to "Honda", "2HG" to "Honda", "2HK" to "Honda", "5FN" to "Honda", "5J6" to "Honda", "5KB" to "Honda",
        "SHH" to "Honda", "3HG" to "Honda", "7FA" to "Honda", "JH4" to "Acura", "19U" to "Acura", "19X" to "Honda", "2HN" to "Acura", "5J8" to "Acura",
        "JN1" to "Nissan", "JN8" to "Nissan", "1N4" to "Nissan", "1N6" to "Nissan", "3N1" to "Nissan", "3N6" to "Nissan", "5N1" to "Nissan",
        "JNK" to "Infiniti", "JNR" to "Infiniti", "5N3" to "Infiniti",
        "KMH" to "Hyundai", "KM8" to "Hyundai", "5NP" to "Hyundai", "5NM" to "Hyundai", "KMU" to "Genesis", "KMT" to "Genesis",
        "KNA" to "Kia", "KND" to "Kia", "KNM" to "Kia", "5XY" to "Kia", "5XX" to "Kia", "3KP" to "Kia",
        "WVW" to "Volkswagen", "WVG" to "Volkswagen", "WV1" to "Volkswagen", "WV2" to "Volkswagen", "1VW" to "Volkswagen", "3VW" to "Volkswagen",
        "3VV" to "Volkswagen", "WAU" to "Audi", "WA1" to "Audi", "WUA" to "Audi", "TRU" to "Audi", "WP0" to "Porsche", "WP1" to "Porsche",
        "WBA" to "BMW", "WBS" to "BMW", "WBX" to "BMW", "WBY" to "BMW", "5UX" to "BMW", "5YM" to "BMW", "4US" to "BMW", "WMW" to "Mini",
        "WDB" to "Mercedes-Benz", "WDD" to "Mercedes-Benz", "WDC" to "Mercedes-Benz", "4JG" to "Mercedes-Benz", "W1K" to "Mercedes-Benz",
        "W1N" to "Mercedes-Benz", "W1V" to "Mercedes-Benz", "55S" to "Mercedes-Benz", "WD3" to "Mercedes-Benz",
        "JF1" to "Subaru", "JF2" to "Subaru", "4S3" to "Subaru", "4S4" to "Subaru", "JM1" to "Mazda", "JM3" to "Mazda", "3MZ" to "Mazda",
        "3MV" to "Mazda", "4F2" to "Mazda", "JA3" to "Mitsubishi", "JA4" to "Mitsubishi", "4A3" to "Mitsubishi", "ML3" to "Mitsubishi",
        "YV1" to "Volvo", "YV4" to "Volvo", "LYV" to "Volvo", "SAL" to "Land Rover", "SAJ" to "Jaguar", "5YJ" to "Tesla", "7SA" to "Tesla",
        "7G2" to "Tesla", "LRW" to "Tesla", "SCA" to "Rolls-Royce", "SCB" to "Bentley", "JS1" to "Suzuki", "JS3" to "Suzuki", "2S3" to "Suzuki",
        "7PD" to "Rivian", "5UY" to "Rivian", "JAL" to "Isuzu", "4S2" to "Isuzu", "WF0" to "Ford", "VF1" to "Renault", "VF3" to "Peugeot",
    )

    private const val YEAR_CODES = "ABCDEFGHJKLMNPRSTVWXY123456789"

    fun isValid(v: String) = v.length == 17 && v.all { it.isLetterOrDigit() } && v.none { it in "IOQ" }

    fun decode(vin: String): VehicleId {
        val v = vin.uppercase().trim()
        if (!isValid(v)) return VehicleId(v, null, null)
        val make = WMI[v.substring(0, 3)] ?: WMI[v.substring(0, 2) + "0"]
        val idx = YEAR_CODES.indexOf(v[9])
        var year: Int? = if (idx < 0) null else 1980 + idx
        // North American rule: a letter in position 7 means the 2010+ cycle.
        if (year != null && v[6].isLetter()) year += 30
        if (year != null && year < 1996 && year + 30 <= java.time.Year.now().value + 1) year += 30
        return VehicleId(v, make, year)
    }

    /** Builds the VIN from Mode 09 PID 02 responses (CAN: one long message; legacy: 5 numbered messages). */
    fun fromMode09(msgs: List<EcuMessage>): String? {
        val candidates = msgs.groupBy { it.ecu }.values.mapNotNull { group ->
            val bytes = if (group.size == 1) group[0].data.drop(3)
            else group.filter { it.data.size >= 3 && it.data[0].u() == 0x49 }.sortedBy { it.data[2].u() }.flatMap { it.data.drop(3) }
            String(bytes.map { it.u().toChar() }.filter { it.isLetterOrDigit() }.toCharArray()).takeLast(17)
        }
        return candidates.firstOrNull { isValid(it) } ?: candidates.firstOrNull { it.length == 17 }
    }
}
