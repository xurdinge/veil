package app.veil.core

import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult

/** Race usable TLS connections rather than declaring success on TCP connect alone. */
@androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
object ConnectionPolicy {
    private var installed=GeckoResult.fromValue<Void>(null)

    fun install() {
        // Necko's RFC 8305 implementation keeps certificate/ALPN validation inside each
        // candidate and dispatches the HTTP request only on the winning connection.
        // Proxy tunnels and protocol upgrades retain their separately gated defaults.
        installed=GeckoPreferenceController.setGeckoPref("network.http.happy_eyeballs_enabled",true,GeckoPreferenceController.PREF_BRANCH_DEFAULT)
    }

    fun ready(): GeckoResult<Void> = installed.then({ GeckoResult.fromValue<Void>(null) },{
        // A future Gecko without this preference must retain its native connection path.
        GeckoResult.fromValue<Void>(null)
    })
}
