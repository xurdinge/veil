package app.veil.ui

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.veil.R
import app.veil.core.tr

/** Reflect the active network, not a saved Gecko preference or a configured but failed server. */
internal fun dnsStatus(active: Boolean?, provider: String?): String = when (active) {
    null -> tr(R.string.lite_system_dns)
    false -> tr(R.string.lite_dns_inactive)
    true -> provider?.takeIf { it.isNotBlank() } ?: tr(R.string.lite_dns_active)
}

@Composable
internal fun SystemDnsRow() {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(ConnectivityManager::class.java) }
    var state by remember { mutableStateOf<Pair<Boolean, String?>?>(null) }
    LifecycleResumeEffect(manager) {
        var listening = true
        var current: Network? = null
        fun update(network: Network?, properties: LinkProperties?) {
            if (!listening || Build.VERSION.SDK_INT < 28) return
            current = network
            state = properties?.let { it.isPrivateDnsActive to it.privateDnsServerName }
        }
        val observer = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = update(network, properties)
            override fun onLost(network: Network) {
                if (network == current) update(null, null)
            }
        }
        if (Build.VERSION.SDK_INT >= 28 && manager != null) {
            runCatching { manager.registerDefaultNetworkCallback(observer, Handler(Looper.getMainLooper())) }
            val network = runCatching { manager.activeNetwork }.getOrNull()
            update(network, network?.let { runCatching { manager.getLinkProperties(it) }.getOrNull() })
        }
        onPauseOrDispose {
            listening = false
            runCatching { manager?.unregisterNetworkCallback(observer) }
        }
    }
    ValueRow(tr(R.string.ui_encrypted_dns), dnsStatus(state?.first, state?.second), chevron = Build.VERSION.SDK_INT >= 28) {
        if (Build.VERSION.SDK_INT >= 28) openSystemDnsSettings(context)
    }
}

private fun openSystemDnsSettings(context: Context) {
    // Some OEMs expose Private DNS only under the network settings screen.
    for (action in listOf("android.settings.PRIVATE_DNS_SETTINGS", Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS)) {
        if (runCatching { context.startActivity(Intent(action).setPackage("com.android.settings")) }.isSuccess) return
    }
    if (runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }.isFailure) {
        Toast.makeText(context, tr(R.string.ui_no_app_can_open_this), Toast.LENGTH_SHORT).show()
    }
}
