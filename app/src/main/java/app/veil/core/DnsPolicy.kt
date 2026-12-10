package app.veil.core

import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

/** The resolver choice belongs to the user; connection setup belongs to Gecko. */
@androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
object DnsPolicy {
    private var pending=GeckoResult.fromValue<Void>(null)

    fun configure(runtime: GeckoRuntime,uri: String): GeckoResult<Void> {
        val previous=pending
        val next=GeckoResult<Void>()
        pending=next
        val start: () -> Unit={
            try {
                apply(runtime,uri).accept({ next.complete(null) },{ next.completeExceptionally(it ?: IllegalStateException("DNS configuration failed")) })
            } catch (error: Exception) { next.completeExceptionally(error) }
        }
        // Rapid settings changes cannot let an older resolver overwrite the latest selection.
        previous.accept({ start() },{ start() })
        return next
    }

    /** Wait for preference installation, never for a network probe or DNS response. */
    fun ready(): GeckoResult<Void> {
        val observed=pending
        val result=GeckoResult<Void>()
        val complete={
            if (observed===pending) result.complete(null)
            else ready().accept({ result.complete(null) },{ result.completeExceptionally(it ?: IllegalStateException("DNS configuration failed")) })
        }
        // TRR_FIRST already permits native fallback; an unsupported preference must not hang a page.
        observed.accept({ complete() },{ complete() })
        return result
    }

    private fun apply(runtime: GeckoRuntime,uri: String): GeckoResult<Void> {
        runtime.settings.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_OFF)
        return GeckoPreferenceController.setGeckoPref("network.trr.mode",GeckoRuntimeSettings.TRR_MODE_OFF,GeckoPreferenceController.PREF_BRANCH_DEFAULT)
            .then {
                // Firefox Android starts in CONFIRM_FAILED: use native DNS immediately, confirm
                // the chosen provider in the background, then let TRR handle retries/backoff.
                GeckoPreferenceController.setGeckoPref("network.trr.start-confirmation-in-failed-state",true,GeckoPreferenceController.PREF_BRANCH_DEFAULT)
            }.then {
                // Custom TRR_FIRST providers bypass DoHController's Android rollout branch.
                // Reuse its bundled query budget so a newly broken provider cannot stall every
                // stylesheet/CDN lookup for the desktop 1500 ms before native fallback.
                GeckoPreferenceController.getGeckoPref("network.android_doh.rollout_request_timeout_ms")
            }.then { pref ->
                val milliseconds=(pref?.value as? Number)?.toInt()
                if (milliseconds == null || milliseconds <= 0) GeckoResult.fromValue<Void>(null)
                else GeckoPreferenceController.setGeckoPref("network.trr.request_timeout_ms",milliseconds,GeckoPreferenceController.PREF_BRANCH_DEFAULT)
            }.then {
                if (uri.isEmpty()) GeckoResult.fromValue<Void>(null)
                else {
                    runtime.settings.setTrustedRecursiveResolverUri(uri)
                    GeckoPreferenceController.setGeckoPref("network.trr.uri",uri,GeckoPreferenceController.PREF_BRANCH_DEFAULT)
                }
            }.then {
                if (uri.isEmpty()) GeckoResult.fromValue<Void>(null)
                else {
                    runtime.settings.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_FIRST)
                    GeckoPreferenceController.setGeckoPref("network.trr.mode",GeckoRuntimeSettings.TRR_MODE_FIRST,GeckoPreferenceController.PREF_BRANCH_DEFAULT)
                }
            }
    }
}
