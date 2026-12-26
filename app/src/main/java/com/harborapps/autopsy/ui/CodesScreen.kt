package com.harborapps.autopsy.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.harborapps.autopsy.Conn
import com.harborapps.autopsy.MainViewModel
import com.harborapps.autopsy.UiState
import com.harborapps.autopsy.core.Dtc
import com.harborapps.autopsy.core.DtcKind
import com.harborapps.autopsy.core.Module
import com.harborapps.autopsy.core.ReadState
import com.harborapps.autopsy.core.VehicleId

@Composable
fun CodesScreen(s: UiState, vm: MainViewModel) {
    val ctx = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }
    @Suppress("UNUSED_VARIABLE") val rev = s.reportRev // recompose when modules mutate
    val rep = s.report

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Trouble codes", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (rep != null) TextButton(onClick = {
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Scan report ${rep.vehicle.display}")
                        .putExtra(Intent.EXTRA_TEXT, rep.toText(vm.settings.imperial)), "Share report"))
                }) { Text("Share") }
            }
        }
        if (s.conn != Conn.CONNECTED && rep == null) item { Text("Connect to the car on the Home tab, then run a full scan.", color = Muted) }
        if (s.conn == Conn.CONNECTED) item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.fullScan() }, enabled = s.busy == null) { Text(if (rep == null) "Full system scan" else "Scan again") }
                OutlinedButton(onClick = { confirmClear = true }, enabled = s.busy == null) { Text("Clear all…") }
            }
        }
        if (rep != null) {
            item {
                SectionCard {
                    if (rep.stopped) Text("Incomplete scan", color = Amber, fontWeight = FontWeight.SemiBold)
                    Text(rep.headline, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(rep.vehicle.display + " · " + rep.protocol, color = Muted, fontSize = 13.sp)
                    (rep.notes + s.clearNotes).forEach { Spacer(Modifier.height(6.dp)); Text(it, color = Amber, fontSize = 13.sp) }
                }
            }
            item { Text("ENGINE / EMISSIONS (generic OBD-II)", color = Muted, fontSize = 12.sp, letterSpacing = 1.sp) }
            val generic = rep.generic.flatMap { (k, r) -> r.codes.flatMap { (ecu, l) -> l.map { Triple(k, ecu, it) } } }
            items(rep.genericLines) { Text(it.text, color = when (it.state) { ReadState.READ -> Ok; ReadState.FAILED -> Amber; else -> Muted }) }
            items(generic) { (_, ecu, d) ->
                val name = rep.obdEcuNames[ecu] ?: "ECU %X".format(ecu)
                DtcCard(d, name, rep.vehicle)
            }
            item { Spacer(Modifier.height(4.dp)); Text("ALL MODULES", color = Muted, fontSize = 12.sp, letterSpacing = 1.sp) }
            items(rep.modules, key = { it.key }) { m -> ModuleCard(m, rep.vehicle, s.busy == null && s.conn == Conn.CONNECTED) { vm.clearModule(m) } }
        }
    }
    if (confirmClear) ClearDialog(s, onConfirm = { confirmClear = false; vm.clearAll() }, onDismiss = { confirmClear = false })
}

@Composable
private fun DtcCard(d: Dtc, where: String, v: VehicleId) {
    val ctx = LocalContext.current
    val color = when (d.kind) { DtcKind.PENDING -> Amber; DtcKind.PERMANENT -> Bad; else -> if (d.active) Bad else Amber }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(d.fullCode, fontFamily = FontFamily.Monospace, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = color)
            Spacer(Modifier.width(10.dp))
            Pill(d.kind.label, color)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                val q = Uri.encode("${d.code} ${v.display.takeIf { it != "Unknown vehicle" } ?: ""}")
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://duckduckgo.com/?q=$q")))
            }) { Text("Look up") }
        }
        Text(d.description, fontSize = 15.sp)
        d.ftbText?.let { Text(it, color = Muted, fontSize = 13.sp) }
        if (d.statusText.isNotEmpty()) Text(d.statusText.joinToString(" · "), color = Muted, fontSize = 12.sp)
        Text(where, color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun ModuleCard(m: Module, v: VehicleId, canClear: Boolean, onClear: () -> Unit) {
    var open by remember(m.key) { mutableStateOf(m.dtcs.isNotEmpty() || m.error != null) }
    val badge = when { m.error != null -> "?" to Amber; m.dtcs.isEmpty() -> "OK" to Ok; else -> "${m.dtcs.size}" to Bad }
    SectionCard(modifier = Modifier.clickable { open = !open }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(m.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(m.address.label + " · " + m.protocol + (if (m.bus.name != "HS_CAN") " · " + m.bus.name.replace('_', '-') else ""), color = Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
            Pill(badge.first, badge.second)
        }
        if (open) {
            Spacer(Modifier.height(8.dp))
            m.partNumber?.let { KeyValue("Part #", it, true) }
            m.software?.let { KeyValue("Software", it, true) }
            m.error?.let { Text("Couldn't read codes: $it", color = Amber, fontSize = 13.sp) }
            m.dtcs.forEach { d ->
                Spacer(Modifier.height(6.dp))
                Row { Text(d.fullCode, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = if (d.active) Bad else Amber) }
                Text(d.description + (d.ftbText?.let { " – $it" } ?: ""), fontSize = 14.sp)
                if (d.statusText.isNotEmpty()) Text(d.statusText.joinToString(" · "), color = Muted, fontSize = 12.sp)
            }
            m.clearResult?.let { Text("Last clear: $it", color = if (it == "cleared") Ok else Amber, fontSize = 13.sp) }
            if (canClear && m.dtcs.isNotEmpty()) TextButton(onClick = onClear) { Text("Clear this module") }
        }
    }
}
