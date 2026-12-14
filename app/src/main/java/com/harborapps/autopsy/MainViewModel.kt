package com.harborapps.autopsy

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.harborapps.autopsy.core.*
import com.harborapps.autopsy.transport.AdapterCandidate
import com.harborapps.autopsy.transport.AdapterFinder
import com.harborapps.autopsy.transport.WifiTransport
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

enum class Conn { DISCONNECTED, CONNECTING, ADAPTER_ONLY, CONNECTED }

data class UiState(
    val conn: Conn = Conn.DISCONNECTED,
    val status: String = "Not connected",
    val adapter: AdapterInfo? = null,
    val adapterName: String? = null,
    val protocol: String? = null,
    val vehicle: VehicleId? = null,
    val monitors: MonitorStatus? = null,
    val busy: String? = null,
    val progress: Float? = null,
    val report: ScanReport? = null,
    val reportRev: Int = 0,
    val clearNotes: List<String> = emptyList(),
    val candidates: List<AdapterCandidate> = emptyList(),
    val searching: Boolean = false,
    val supportedPids: Set<Int> = emptySet(),
    val selectedPids: List<Int> = listOf(0x0C, 0x0D, 0x05, 0x04, 0x11, 0x0F, 0x42, 0x2F),
    val live: Map<Int, Double> = emptyMap(),
    val liveRunning: Boolean = false,
    val freezeFrame: Pair<String?, Map<Int, Double>>? = null,
    val terminal: List<String> = emptyList(),
    val log: List<String> = emptyList(),
    val message: String? = null,
)

class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("autopsy", Context.MODE_PRIVATE)
    var imperial: Boolean get() = p.getBoolean("imperial", true); set(v) = p.edit().putBoolean("imperial", v).apply()
    var deepScan: Boolean get() = p.getBoolean("deep", true); set(v) = p.edit().putBoolean("deep", v).apply()
    var scan29: Boolean get() = p.getBoolean("s29", true); set(v) = p.edit().putBoolean("s29", v).apply()
    var secondaryBus: Boolean get() = p.getBoolean("msc", false); set(v) = p.edit().putBoolean("msc", v).apply()
    var lastAdapter: String? get() = p.getString("last", null); set(v) = p.edit().putString("last", v).apply()
    var wifiHost: String get() = p.getString("wifiHost", "192.168.0.10")!!; set(v) = p.edit().putString("wifiHost", v).apply()
    var wifiPort: Int get() = p.getInt("wifiPort", 35000); set(v) = p.edit().putInt("wifiPort", v).apply()
    var autoConnectOnLaunch: Boolean get() = p.getBoolean("autoLaunch", false); set(v) = p.edit().putBoolean("autoLaunch", v).apply()
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val settings = Settings(app)
    private val finder = AdapterFinder(app)
    /** One thread owns the adapter: ELM chips can only do one thing at a time. */
    private val io = Executors.newSingleThreadExecutor { Thread(it, "obd-io").apply { isDaemon = true } }.asCoroutineDispatcher()

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private var elm: Elm327? = null
    private var scanner: Scanner? = null
    private var liveJob: Job? = null
    @Volatile private var cancelFlag = false

    private val logBuf = ArrayDeque<String>()
    private fun log(s: String) {
        synchronized(logBuf) { logBuf.addLast(s); while (logBuf.size > 800) logBuf.removeFirst() }
    }
    private fun publishLog() = _state.update { it.copy(log = synchronized(logBuf) { logBuf.toList() }) }

    fun toast(m: String?) = _state.update { it.copy(message = m) }

    // ------------------------------------------------------------------ connecting

    fun findAdapters() {
        if (_state.value.searching) return
        _state.update { it.copy(searching = true) }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val list = ArrayList<AdapterCandidate>()
            runCatching { list += finder.bonded() }
            _state.update { it.copy(candidates = list.toList()) }
            runCatching { finder.scanBle(5000) }.getOrDefault(emptyList()).forEach { c -> if (list.none { it.address == c.address }) list += c }
            list += AdapterCandidate(com.harborapps.autopsy.core.Transport.Kind.WIFI, "Wi-Fi adapter ${settings.wifiHost}:${settings.wifiPort}", "${settings.wifiHost}:${settings.wifiPort}")
            _state.update { it.copy(candidates = list.sortedByDescending { c -> c.likelyObd }, searching = false) }
        }
    }

    fun autoConnect() = connectWith(null)

    fun connectWith(c: AdapterCandidate?) {
        if (_state.value.conn == Conn.CONNECTING) return
        disconnect(silent = true)
        _state.update { it.copy(conn = Conn.CONNECTING, status = "Looking for your adapter…") }
        viewModelScope.launch(io) {
            val status: (String) -> Unit = { s -> _state.update { it.copy(status = s) } }
            val result = if (c != null) { status("Opening ${c.name}…"); finder.openAndVerify(c, ::log)?.let { c to it } }
                         else finder.autoConnect(settings.lastAdapter?.let { AdapterCandidate.fromKey(it) }, settings.wifiHost to settings.wifiPort, status, ::log)
            if (result == null) {
                publishLog()
                _state.update { it.copy(conn = Conn.DISCONNECTED, status = "No adapter answered",
                    message = "Couldn't reach an adapter. Make sure it's plugged in, the key is on, and it's paired (Bluetooth) or you're joined to its Wi-Fi.") }
                return@launch
            }
            val (cand, e) = result
            settings.lastAdapter = cand.key
            elm = e; scanner = Scanner(e, ::log)
            _state.update { it.copy(conn = Conn.ADAPTER_ONLY, adapter = e.info, adapterName = cand.name, status = "Adapter found – talking to the car…") }
            connectVehicleInner()
        }
    }

    private fun connectVehicleInner() {
        val e = elm ?: return
        val sc = scanner ?: return
        if (!e.connectVehicle()) {
            publishLog()
            _state.update { it.copy(conn = Conn.ADAPTER_ONLY, status = "Adapter OK, but the car didn't answer",
                message = "Turn the ignition to ON (engine running is fine) and tap Retry. Battery reads ${e.batteryVoltage()}.") }
            return
        }
        val v = runCatching { sc.identify() }.getOrDefault(VehicleId("", null, null))
        val pids = runCatching { sc.obd.loadSupportedPids() }.getOrDefault(emptySet())
        val mon = runCatching { sc.obd.monitorStatus() }.getOrNull()
        publishLog()
        _state.update {
            it.copy(conn = Conn.CONNECTED, vehicle = v, protocol = Elm327.PROTOCOLS[e.vehicleProtocol], monitors = mon, supportedPids = pids,
                status = "Connected", adapter = e.info.copy(voltage = e.batteryVoltage()),
                message = if (v.hasSecurityGateway) "Secure Gateway vehicle: reading works; clearing body/chassis codes will be refused without an unlock." else null)
        }
    }

    fun retryVehicle() = viewModelScope.launch(io) { _state.update { it.copy(status = "Talking to the car…") }; connectVehicleInner() }

    fun disconnect(silent: Boolean = false) {
        stopLive()
        val e = elm; elm = null; scanner = null
        viewModelScope.launch(io) { runCatching { e?.transport?.close() } }
        if (!silent) _state.update { UiState(candidates = it.candidates, log = it.log, terminal = it.terminal) }
    }

    // ------------------------------------------------------------------ scanning

    private fun guard(block: suspend () -> Unit) {
        if (_state.value.busy != null) return
        if (scanner == null) { toast("Connect to the car first"); return }
        stopLive()
        viewModelScope.launch(io) {
            try { block() } catch (e: Exception) {
                log("! ${e.message}")
                _state.update { it.copy(message = "Lost the adapter: ${e.message}") }
                if (e is java.io.IOException && elm?.transport?.isOpen == false) disconnect()
            } finally {
                publishLog()
                _state.update { it.copy(busy = null, progress = null) }
            }
        }
    }

    fun fullScan() = guard {
        cancelFlag = false
        val sc = scanner!!
        val opts = ScanOptions(deep = settings.deepScan, include29Bit = settings.scan29, includeSecondaryBuses = settings.secondaryBus)
        _state.update { it.copy(busy = "Scanning", progress = 0f, clearNotes = emptyList()) }
        val rep = sc.scan(opts, { p -> _state.update { it.copy(busy = p.message, progress = p.fraction) } }, { cancelFlag })
        _state.update { it.copy(report = rep, reportRev = it.reportRev + 1, monitors = rep.monitors ?: it.monitors) }
    }

    fun cancel() { cancelFlag = true }

    fun clearAll() = guard {
        val sc = scanner!!
        val rep = _state.value.report
        _state.update { it.copy(busy = "Clearing codes", progress = 0f) }
        val notes = sc.clearAll(rep?.modules ?: emptyList()) { p -> _state.update { it.copy(busy = p.message, progress = p.fraction) } }
        // Re-read so the screen shows what actually went away.
        _state.update { it.copy(busy = "Re-reading codes", progress = 0f) }
        val codes = LinkedHashMap<DtcKind, Map<Long, List<Dtc>>>()
        for (k in listOf(DtcKind.STORED, DtcKind.PENDING, DtcKind.PERMANENT)) codes[k] = runCatching { sc.obd.readCodes(k) }.getOrDefault(emptyMap())
        rep?.let { sc.rescanModules(it.modules) { p -> _state.update { s -> s.copy(progress = p.fraction) } } }
        val mon = runCatching { sc.obd.monitorStatus() }.getOrNull()
        val newRep = rep?.let { ScanReport(it.vehicle, it.adapter, it.protocol, mon, codes, it.obdEcuNames, it.modules, it.notes) }
        _state.update { it.copy(report = newRep ?: it.report, reportRev = it.reportRev + 1, monitors = mon, clearNotes = notes) }
    }

    fun clearModule(m: Module) = guard {
        _state.update { it.copy(busy = "Clearing ${m.name}") }
        m.clearResult = scanner!!.clearOne(m)
        scanner!!.rescanModules(listOf(m)) {}
        _state.update { it.copy(reportRev = it.reportRev + 1, message = "${m.name}: ${m.clearResult}") }
    }

    fun clearEmissionsOnly() = guard {
        _state.update { it.copy(busy = "Clearing emissions codes") }
        val ok = scanner!!.obd.clearCodes()
        _state.update { it.copy(message = if (ok) "Emissions codes cleared" else "Engine computer didn't confirm – try key on, engine off") }
    }

    // ------------------------------------------------------------------ live data

    fun togglePid(id: Int) = _state.update {
        val sel = if (id in it.selectedPids) it.selectedPids - id else it.selectedPids + id
        it.copy(selectedPids = sel)
    }

    fun startLive() {
        if (liveJob?.isActive == true || scanner == null || _state.value.busy != null) return
        _state.update { it.copy(liveRunning = true) }
        liveJob = viewModelScope.launch(io) {
            while (isActive) {
                val sel = _state.value.selectedPids.mapNotNull { Pids.byId[it] }
                    .filter { _state.value.supportedPids.isEmpty() || it.id in _state.value.supportedPids }
                if (sel.isEmpty()) { delay(500); continue }
                try {
                    val vals = scanner?.obd?.read(sel) ?: break
                    _state.update { it.copy(live = it.live + vals) }
                } catch (e: Exception) {
                    log("! live: ${e.message}"); _state.update { it.copy(message = "Live data stopped: ${e.message}") }; break
                }
            }
            _state.update { it.copy(liveRunning = false) }
        }
    }

    fun stopLive() { liveJob?.cancel(); liveJob = null; _state.update { it.copy(liveRunning = false) } }

    fun readFreezeFrame() = guard {
        _state.update { it.copy(busy = "Reading freeze frame") }
        _state.update { it.copy(freezeFrame = scanner!!.obd.freezeFrame()) }
    }

    fun refreshStatus() = guard {
        _state.update { it.copy(busy = "Refreshing") }
        val mon = scanner!!.obd.monitorStatus()
        _state.update { it.copy(monitors = mon, adapter = elm?.info?.copy(voltage = elm?.batteryVoltage().orEmpty())) }
    }

    // ------------------------------------------------------------------ terminal

    fun terminal(cmd: String) {
        val e = elm ?: run { toast("Connect an adapter first"); return }
        stopLive()
        viewModelScope.launch(io) {
            val lines = try { e.raw(cmd.trim(), 8000) } catch (ex: Exception) { listOf("! ${ex.message}") }
            _state.update { it.copy(terminal = (it.terminal + "> $cmd" + lines).takeLast(400)) }
        }
    }

    fun clearTerminal() = _state.update { it.copy(terminal = emptyList()) }

    override fun onCleared() { runCatching { elm?.transport?.close() }; io.close() }
}
