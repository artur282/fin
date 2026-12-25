package com.artur282.fin.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.artur282.fin.domain.LocalNetwork

/** Asks Android for ACCESS_LOCAL_NETWORK only when the URL targets a LAN host. */
class LocalNetworkAccessGate(private val context: Context) {
    fun needsPermission(baseUrl: String): Boolean {
        if (!LocalNetwork.requiresRuntimePermission(Build.VERSION.SDK_INT)) return false
        if (!LocalNetwork.requiresLocalNetworkPermission(baseUrl)) return false
        return ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_LOCAL_NETWORK,
        ) != PackageManager.PERMISSION_GRANTED
    }
}

typealias RequestLocalNetworkAccess = (
    url: String,
    onGranted: () -> Unit,
    onDenied: () -> Unit,
) -> Unit

@Composable
fun rememberLocalNetworkAccess(): RequestLocalNetworkAccess {
    val context = LocalContext.current
    val gate = remember(context) { LocalNetworkAccessGate(context) }
    var pendingGranted by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingDenied by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val onGranted = pendingGranted
        val onDenied = pendingDenied
        pendingGranted = null
        pendingDenied = null
        if (granted) onGranted?.invoke() else onDenied?.invoke()
    }
    return remember(gate, launcher) {
        { url, onGranted, onDenied ->
            if (gate.needsPermission(url)) {
                pendingGranted = onGranted
                pendingDenied = onDenied
                launcher.launch(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
            } else {
                onGranted()
            }
        }
    }
}
