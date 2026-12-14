package com.harborapps.autopsy

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.harborapps.autopsy.ui.*

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val perms: Array<String> = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { AutoPsyTheme { App() } }
    }

    @Composable
    private fun App() {
        val s by vm.state.collectAsStateWithLifecycle()
        var tab by rememberSaveable { mutableIntStateOf(0) }
        val snack = remember { SnackbarHostState() }
        var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (!res.values.all { it }) vm.toast("Without Bluetooth permission only Wi-Fi adapters can be used.")
            pending?.invoke() // Wi-Fi still works without it
            pending = null
        }
        val needPerms: (() -> Unit) -> Unit = { action ->
            if (perms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) action()
            else { pending = action; launcher.launch(perms) }
        }

        LaunchedEffect(s.message) { s.message?.let { snack.showSnackbar(it, withDismissAction = true); vm.toast(null) } }

        Scaffold(
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                NavigationBar {
                    listOf("Home" to Icons.Filled.Home, "Codes" to Icons.Filled.Warning, "Live" to Icons.Filled.PlayArrow, "More" to Icons.Filled.Build)
                        .forEachIndexed { i, (label, icon) ->
                            NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Icon(icon, label) }, label = { Text(label) })
                        }
                }
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                BusyBar(s.busy, s.progress, if (s.busy?.startsWith("Sweep") == true || s.busy?.startsWith("Reading") == true || s.busy?.startsWith("Checking") == true) vm::cancel else null)
                Box(Modifier.weight(1f)) {
                    when (tab) {
                        0 -> HomeScreen(s, vm, needPerms) { tab = 1 }
                        1 -> CodesScreen(s, vm)
                        2 -> LiveScreen(s, vm)
                        else -> MoreScreen(s, vm)
                    }
                }
            }
        }
    }
}
