package com.harborapps.autopsy.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.harborapps.autopsy.Conn
import com.harborapps.autopsy.MainViewModel
import com.harborapps.autopsy.UiState
import com.harborapps.autopsy.core.Pids
import com.harborapps.autopsy.core.ReadState

@Composable
fun MoreScreen(s: UiState, vm: MainViewModel) {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Freeze frame", "Terminal", "Settings", "Log", "About")
    Column {
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        when (tab) {
            0 -> FreezeFrame(s, vm)
            1 -> Terminal(s, vm)
            2 -> SettingsPane(vm)
            3 -> LogPane(s)
            else -> About()
        }
    }
}

@Composable
private fun FreezeFrame(s: UiState, vm: MainViewModel) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("A snapshot the engine computer saved the moment the check-engine light came on.", color = Muted)
        Button(onClick = { vm.readFreezeFrame() }, enabled = s.conn == Conn.CONNECTED && s.busy == null) { Text("Read freeze frame") }
        s.freezeFrame?.let { ff ->
            SectionCard {
                if (ff.state == ReadState.FAILED) Text("Couldn't read the freeze frame: ${ff.detail ?: "no answer"}", color = Amber)
                else if (ff.state == ReadState.NOT_REPORTED) Text("The car didn't send a freeze frame. That's common when no codes are stored, but it doesn't prove it.", color = Muted)
                else if (ff.code == null) Text("No freeze frame stored.", color = Ok)
                else {
                    Text("Triggered by ${ff.code}", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    ff.values.forEach { (id, v) ->
                        val p = Pids.byId[id] ?: return@forEach
                        KeyValue(p.name, "%.1f %s".format(p.unit.convert(v, vm.settings.imperial), p.unit.label(vm.settings.imperial)))
                    }
                }
            }
        }
    }
}

@Composable
private fun Terminal(s: UiState, vm: MainViewModel) {
    var cmd by remember { mutableStateOf("") }
    Column(Modifier.padding(16.dp)) {
        Text("Talk to the adapter directly: AT/ST commands or raw hex (e.g. ATSH7E0 then 22F190). " +
            "Anything you send goes straight to the car – writes are your responsibility.", color = Muted, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(cmd, { cmd = it.uppercase() }, Modifier.weight(1f), singleLine = true, placeholder = { Text("ATI") },
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (cmd.isNotBlank()) { vm.terminal(cmd); cmd = "" } }))
            Spacer(Modifier.width(8.dp))
            Button(onClick = { if (cmd.isNotBlank()) { vm.terminal(cmd); cmd = "" } }) { Text("Send") }
        }
        TextButton(onClick = { vm.clearTerminal() }) { Text("Clear") }
        Column(Modifier.verticalScroll(rememberScrollState(), reverseScrolling = true)) {
            s.terminal.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = if (it.startsWith(">")) Amber else MaterialTheme.colorScheme.onSurface) }
        }
    }
}

@Composable
private fun SettingsPane(vm: MainViewModel) {
    val st = vm.settings
    var imperial by remember { mutableStateOf(st.imperial) }
    var deep by remember { mutableStateOf(st.deepScan) }
    var s29 by remember { mutableStateOf(st.scan29) }
    var msc by remember { mutableStateOf(st.secondaryBus) }
    var host by remember { mutableStateOf(st.wifiHost) }
    var port by remember { mutableStateOf(st.wifiPort.toString()) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Toggle("US units (mph, °F, psi)", imperial) { imperial = it; st.imperial = it }
        Toggle("Deep scan – sweep every module ID", deep, "Finds modules that aren't in any table. Takes 1–3 minutes on Bluetooth.") { deep = it; st.deepScan = it }
        Toggle("Include 29-bit addresses", s29, "Honda/Acura, newer GM, Volvo and others. Adds ~40 s.") { s29 = it; st.scan29 = it }
        Toggle("Ford MS-CAN / GM single-wire CAN", msc, "Needs an OBDLink MX/MX+/EX (or another STN adapter with those transceivers). Experimental.") { msc = it; st.secondaryBus = it }
        Text("Wi-Fi adapter address", color = Muted, fontSize = 13.sp)
        Row {
            OutlinedTextField(host, { host = it; st.wifiHost = it.trim() }, Modifier.weight(1f), singleLine = true, label = { Text("IP") })
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(port, { port = it.filter(Char::isDigit); port.toIntOrNull()?.let { p -> st.wifiPort = p } }, Modifier.width(110.dp), singleLine = true, label = { Text("Port") })
        }
        TextButton(onClick = { st.lastAdapter = null }) { Text("Forget last adapter") }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label)
            hint?.let { Text(it, color = Muted, fontSize = 12.sp) }
        }
        Switch(value, onChange)
    }
}

@Composable
private fun LogPane(s: UiState) {
    Column(Modifier.verticalScroll(rememberScrollState(), reverseScrolling = true).padding(12.dp)) {
        if (s.log.isEmpty()) Text("Adapter traffic shows up here after you connect.", color = Muted)
        s.log.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = if (it.startsWith(">")) Amber else if (it.startsWith("!")) Bad else Muted) }
    }
}

@Composable
private fun About() {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("AutoPsy", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Amber)
        Text("An autopsy for your car: every module, every code, in plain English. Free, offline, no ads, no tracking, no accounts.")
        SectionCard("What it reads") {
            Text("• Every 1996+ car: engine/emissions codes (stored, pending, permanent), readiness, freeze frame, live data, VIN.\n" +
                "• CAN cars (most 2008+, many earlier): every module that answers standard diagnostics – ABS, airbag, body, cluster, steering, climate… " +
                "found by sweeping all diagnostic IDs, not a fixed list.\n" +
                "• Older non-CAN buses (J1850, K-line): engine/emissions only for now.")
        }
        SectionCard("Adapters") {
            Text("Any ELM327-compatible adapter over Bluetooth Classic, Bluetooth LE or Wi-Fi: OBDLink, vLinker, Vgate, Veepeak, Konnwei, BAFX, Carista and the generic clones. " +
                "BlueDriver and OBDeleven are locked to their own apps by design and can't work with any other app.")
        }
        SectionCard("Module coding (planned)") {
            Text("The groundwork is here (UDS reads/writes, multi-frame requests, raw terminal). Writing settings needs per-make data tables, " +
                "and many writes need a security unlock that differs per manufacturer. It will come as a separate, clearly-marked mode with backups first.")
        }
    }
}
