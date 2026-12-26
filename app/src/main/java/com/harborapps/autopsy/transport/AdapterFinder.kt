package com.harborapps.autopsy.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.harborapps.autopsy.core.Elm327
import com.harborapps.autopsy.core.Transport

data class AdapterCandidate(
    val kind: Transport.Kind,
    val name: String,
    /** MAC address, or host:port for Wi-Fi. */
    val address: String,
    val likelyObd: Boolean = true,
    val note: String? = null,
) {
    val key get() = "${kind.name}|$address|$name"
    companion object {
        fun fromKey(k: String): AdapterCandidate? = k.split("|").takeIf { it.size >= 3 }?.let {
            runCatching { AdapterCandidate(Transport.Kind.valueOf(it[0]), it.drop(2).joinToString("|"), it[1]) }.getOrNull()
        }
    }
}

@SuppressLint("MissingPermission")
class AdapterFinder(private val context: Context) {

    companion object {
        val OBD_NAME = Regex("(?i)(obd|elm|327|vlink|v-link|vgate|icar|veepeak|konnwei|kw9|obdlink|carista|scan|bafx|kiwi|lelink|ieg|panlong|nonda|zus|foseal|motopower|thinkcar|thinkobd|launch|carly|autophix|ancel|topdon|xtool|v-checker|kingbolen|android-vlink|ios-vlink|vdiag|wifi_obd|dongle|diag)")
        /** These speak an encrypted, app-locked protocol – no third-party app can use them. */
        val LOCKED = Regex("(?i)(bluedriver|obdeleven)")
    }

    private val bt = context.getSystemService(BluetoothManager::class.java)?.adapter

    val bluetoothOn get() = bt?.isEnabled == true

    fun bonded(): List<AdapterCandidate> {
        val devs = runCatching { bt?.bondedDevices?.toList() }.getOrNull().orEmpty()
        return devs.map { d ->
            val name = d.name ?: d.address
            val kind = if (d.type == BluetoothDevice.DEVICE_TYPE_LE) Transport.Kind.BLE else Transport.Kind.BLUETOOTH_CLASSIC
            AdapterCandidate(kind, name, d.address, OBD_NAME.containsMatchIn(name), lockNote(name))
        }.sortedByDescending { it.likelyObd }
    }

    private fun lockNote(name: String) = if (LOCKED.containsMatchIn(name)) "Locked to its own app – can't be used by any other app" else null

    /** Blocking BLE scan. Keeps anything that advertises a known serial service or has an OBD-ish name. */
    fun scanBle(ms: Long = 6000): List<AdapterCandidate> {
        val scanner = bt?.bluetoothLeScanner ?: return emptyList()
        val found = LinkedHashMap<String, AdapterCandidate>()
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                val name = r.scanRecord?.deviceName ?: r.device.name ?: return
                val svc = r.scanRecord?.serviceUuids?.map { it.uuid }.orEmpty()
                val known = svc.any { it in BleTransport.KNOWN_SERVICES }
                val likely = known || OBD_NAME.containsMatchIn(name)
                found[r.device.address] = AdapterCandidate(Transport.Kind.BLE, name, r.device.address, likely, lockNote(name))
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        runCatching { scanner.startScan(null, settings, cb) }.onFailure { return emptyList() }
        Thread.sleep(ms)
        runCatching { scanner.stopScan(cb) }
        return found.values.sortedByDescending { it.likelyObd }
    }

    fun onWifi(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    fun transportFor(c: AdapterCandidate): Transport = when (c.kind) {
        Transport.Kind.WIFI -> { val (h, p) = c.address.split(":"); WifiTransport(context, h, p.toInt()) }
        Transport.Kind.BLE -> BleTransport(context, bt!!.getRemoteDevice(c.address))
        else -> BluetoothClassicTransport(bt!!, bt.getRemoteDevice(c.address))
    }

    /** Opens the link and makes sure an ELM-compatible chip is on the other end. */
    fun openAndVerify(c: AdapterCandidate, log: (String) -> Unit): Elm327? {
        if (c.note != null && LOCKED.containsMatchIn(c.name)) { log("Skipping ${c.name}: ${c.note}"); return null }
        var t: Transport? = null
        return try {
            t = transportFor(c) // can throw: Bluetooth permission withdrawn, mistyped Wi-Fi address
            if (t is WifiTransport) t.open(1500) else t.open()
            val elm = Elm327(t, log)
            val info = elm.initialize()
            if (info.version.isBlank()) { t.close(); null } else elm
        } catch (e: Exception) {
            log("${c.name}: ${e.message}")
            t?.close(); null
        }
    }

    /**
     * Tries, in order: the last adapter that worked, paired Bluetooth adapters with OBD-ish names,
     * a BLE scan, then the usual Wi-Fi dongle addresses (if the phone is on a Wi-Fi network).
     */
    fun autoConnect(last: AdapterCandidate?, extraWifi: Pair<String, Int>?, status: (String) -> Unit, log: (String) -> Unit): Pair<AdapterCandidate, Elm327>? {
        val tried = HashSet<String>()
        fun attempt(c: AdapterCandidate): Pair<AdapterCandidate, Elm327>? {
            if (!tried.add(c.kind.name + c.address)) return null
            status("Trying ${c.name}…")
            return openAndVerify(c, log)?.let { c to it }
        }
        last?.let { attempt(it)?.let { r -> return r } }
        if (bluetoothOn) {
            for (c in bonded().filter { it.likelyObd && it.note == null }) attempt(c)?.let { return it }
            status("Scanning for Bluetooth LE adapters…")
            for (c in scanBle().filter { it.likelyObd && it.note == null }) attempt(c)?.let { return it }
        }
        if (onWifi()) {
            val hosts = listOfNotNull(extraWifi) + WifiTransport.COMMON
            for ((h, p) in hosts) attempt(AdapterCandidate(Transport.Kind.WIFI, "Wi-Fi $h:$p", "$h:$p"))?.let { return it }
        }
        return null
    }
}
