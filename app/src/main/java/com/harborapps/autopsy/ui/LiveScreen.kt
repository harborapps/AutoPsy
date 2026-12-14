package com.harborapps.autopsy.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.harborapps.autopsy.Conn
import com.harborapps.autopsy.MainViewModel
import com.harborapps.autopsy.UiState
import com.harborapps.autopsy.core.Pid
import com.harborapps.autopsy.core.Pids

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveScreen(s: UiState, vm: MainViewModel) {
    var picking by remember { mutableStateOf(false) }
    val imperial = vm.settings.imperial
    val available = Pids.all.filter { s.supportedPids.isEmpty() || it.id in s.supportedPids }
    val shown = s.selectedPids.mapNotNull { Pids.byId[it] }.filter { it in available }

    DisposableEffect(Unit) { onDispose { vm.stopLive() } }

    LazyVerticalGrid(GridCells.Adaptive(160.dp), contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Live data", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { picking = !picking }) { Text(if (picking) "Done" else "Choose") }
                Spacer(Modifier.width(8.dp))
                if (s.liveRunning) Button(onClick = { vm.stopLive() }) { Text("Stop") }
                else Button(onClick = { vm.startLive() }, enabled = s.conn == Conn.CONNECTED && s.busy == null) { Text("Start") }
            }
        }
        if (picking) item(span = { GridItemSpan(maxLineSpan) }) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                available.forEach { p ->
                    FilterChip(selected = p.id in s.selectedPids, onClick = { vm.togglePid(p.id) }, label = { Text(p.name, fontSize = 12.sp) })
                }
            }
        }
        if (s.conn != Conn.CONNECTED) item(span = { GridItemSpan(maxLineSpan) }) { Text("Connect to the car first.", color = Muted) }
        items(shown, key = { it.id }) { p -> Gauge(p, s.live[p.id], imperial) }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Tip: fewer values = faster updates. Bluetooth clones manage ~5–10 readings/second total; OBDLink/vLinker 20+.", color = Muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun Gauge(p: Pid, raw: Double?, imperial: Boolean) {
    val v = raw?.let { p.unit.convert(it, imperial) }
    val lo = p.unit.convert(p.min, imperial); val hi = p.unit.convert(p.max, imperial)
    SectionCard {
        Text(p.name, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(v?.let { if (kotlin.math.abs(it) >= 100) "%.0f".format(it) else "%.1f".format(it) } ?: "—", fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(4.dp))
            Text(p.unit.label(imperial), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 5.dp))
        }
        val frac = if (v == null || hi <= lo) 0f else ((v - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f)
        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().height(4.dp))
    }
}
