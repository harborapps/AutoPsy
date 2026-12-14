package com.harborapps.autopsy.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.harborapps.autopsy.Conn
import com.harborapps.autopsy.MainViewModel
import com.harborapps.autopsy.UiState
import com.harborapps.autopsy.core.Transport

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(s: UiState, vm: MainViewModel, needPerms: (() -> Unit) -> Unit, goCodes: () -> Unit) {
    var showPicker by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("AutoPsy", fontSize = 30.sp, fontWeight = FontWeight.Black, color = Amber)
        Text("Find out what's wrong with your car. Free – no ads, no accounts, no paywalls.", color = Muted, fontSize = 13.sp)

        SectionCard("Adapter") {
            val color = when (s.conn) { Conn.CONNECTED -> Ok; Conn.DISCONNECTED -> Muted; else -> Amber }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(when (s.conn) { Conn.CONNECTED -> "Connected"; Conn.CONNECTING -> "Connecting"; Conn.ADAPTER_ONLY -> "Adapter only"; else -> "Offline" }, color)
                Spacer(Modifier.width(10.dp))
                Text(s.status, fontSize = 14.sp, modifier = Modifier.weight(1f))
            }
            s.adapter?.let { a ->
                Spacer(Modifier.height(8.dp))
                KeyValue("Device", s.adapterName ?: "")
                KeyValue("Chip", listOf(a.version, a.stnId).filter { it.isNotBlank() }.joinToString(" · "))
                if (a.voltage.isNotBlank()) KeyValue("Battery", a.voltage)
                if (a.likelyClone) Text("Looks like a clone chip – generic codes and live data are fine; deep module scans may be patchy.", color = Amber, fontSize = 12.sp)
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (s.conn) {
                    Conn.DISCONNECTED -> {
                        Button(onClick = { needPerms { vm.autoConnect() } }) { Text("Auto-connect") }
                        OutlinedButton(onClick = { needPerms { vm.findAdapters(); showPicker = true } }) { Text("Choose adapter") }
                    }
                    Conn.CONNECTING -> CircularProgressIndicator(Modifier.size(28.dp))
                    Conn.ADAPTER_ONLY -> {
                        Button(onClick = { vm.retryVehicle() }) { Text("Retry car") }
                        OutlinedButton(onClick = { vm.disconnect() }) { Text("Disconnect") }
                    }
                    Conn.CONNECTED -> {
                        OutlinedButton(onClick = { vm.refreshStatus() }) { Text("Refresh") }
                        OutlinedButton(onClick = { vm.disconnect() }) { Text("Disconnect") }
                    }
                }
            }
        }

        if (s.conn == Conn.CONNECTED) {
            s.vehicle?.let { v ->
                SectionCard("Vehicle") {
                    Text(v.display, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    KeyValue("VIN", v.vin.ifEmpty { "not reported" }, mono = true)
                    KeyValue("Protocol", s.protocol ?: "")
                    if (v.hasSecurityGateway) {
                        Spacer(Modifier.height(6.dp))
                        Text("Secure Gateway: reading works. Clearing body/chassis modules is blocked by the car until it's unlocked (AutoAuth or a bypass cable).",
                            color = Amber, fontSize = 13.sp)
                    }
                }
            }
            s.monitors?.let { m ->
                SectionCard("Check engine") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (m.milOn) "LIGHT ON" else "Light off", color = if (m.milOn) Bad else Ok, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(12.dp))
                        Text("${m.dtcCount} emissions code(s) · ${if (m.compressionIgnition) "diesel" else "gas"}", color = Muted)
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Readiness monitors (needed for inspection)", color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        m.monitors.filter { it.available }.forEach { Pill((if (it.complete) "✓ " else "… ") + it.name, if (it.complete) Ok else Amber) }
                    }
                }
            }
            Button(onClick = { vm.fullScan(); goCodes() }, modifier = Modifier.fillMaxWidth().height(56.dp), enabled = s.busy == null) {
                Text("Full system scan", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.fillMaxWidth(), enabled = s.busy == null) { Text("Clear all codes…") }
        }
    }

    if (showPicker) AdapterPicker(s, onPick = { showPicker = false; vm.connectWith(it) }, onRescan = { vm.findAdapters() }, onDismiss = { showPicker = false })
    if (confirmClear) ClearDialog(s, onConfirm = { confirmClear = false; vm.clearAll(); goCodes() }, onDismiss = { confirmClear = false })
}

@Composable
fun ClearDialog(s: UiState, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val modules = s.report?.modules?.size ?: 0
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clear all codes?") },
        text = {
            Text(buildString {
                append("This clears emissions codes")
                if (modules > 0) append(" and the memory of all $modules modules from your last scan") else append(" (run a full scan first to clear every module too)")
                append(".\n\nIt also resets the readiness monitors, so the car won't pass an emissions inspection until it's been driven for a few days. ")
                append("If a fault is still there, its code and warning light will come right back.\n\nKey on, engine off works best.")
            })
        },
        confirmButton = { Button(onClick = onConfirm) { Text("Clear") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun AdapterPicker(s: UiState, onPick: (com.harborapps.autopsy.transport.AdapterCandidate) -> Unit, onRescan: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose adapter") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (s.searching) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Searching…", color = Muted)
                }
                if (s.candidates.isEmpty() && !s.searching) Text("Nothing found. Pair Bluetooth adapters in Android settings first (PIN is usually 1234 or 0000), or join a Wi-Fi adapter's network.", color = Muted)
                s.candidates.forEach { c ->
                    Column(Modifier.fillMaxWidth().clickable(enabled = c.note == null) { onPick(c) }.padding(vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.name, fontWeight = if (c.likelyObd) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
                            Pill(when (c.kind) { Transport.Kind.BLE -> "BLE"; Transport.Kind.WIFI -> "Wi-Fi"; else -> "Bluetooth" }, Muted)
                        }
                        Text(c.note ?: c.address, color = if (c.note != null) Bad else Muted, fontSize = 12.sp)
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = onRescan) { Text("Search again") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
