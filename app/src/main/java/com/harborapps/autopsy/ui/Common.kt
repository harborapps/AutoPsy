package com.harborapps.autopsy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Amber = Color(0xFFFFB020)
val Ok = Color(0xFF3DDC84)
val Bad = Color(0xFFFF5A4E)
val Muted = Color(0xFF9AA0A6)

private val scheme = darkColorScheme(
    primary = Amber, onPrimary = Color(0xFF1B1300),
    secondary = Color(0xFF8AB4F8), background = Color(0xFF0F1113), surface = Color(0xFF16191C),
    surfaceVariant = Color(0xFF1E2226), onSurface = Color(0xFFE8EAED), onSurfaceVariant = Color(0xFFB8BCC2),
    error = Bad,
)

@Composable
fun AutoPsyTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, content = content)

@Composable
fun SectionCard(title: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(16.dp)) {
            if (title != null) {
                Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = Muted, letterSpacing = 1.2.sp)
                Spacer(Modifier.height(8.dp))
            }
            content()
        }
    }
}

@Composable
fun Pill(text: String, color: Color) {
    Box(
        Modifier.background(color.copy(alpha = 0.16f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 3.dp),
    ) { Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
fun KeyValue(k: String, v: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Text(k, color = Muted, modifier = Modifier.width(110.dp), fontSize = 14.sp)
        Text(v, fontSize = 14.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
    }
}

@Composable
fun BusyBar(message: String?, progress: Float?, onCancel: (() -> Unit)?) {
    if (message == null) return
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(message, modifier = Modifier.weight(1f), fontSize = 14.sp)
                if (onCancel != null) TextButton(onClick = onCancel) { Text("Stop") }
            }
            if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}
