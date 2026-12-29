package app.veil.core

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

object DefaultBrowser {
    // Some Android-compatible systems expose the service without the browser role.
    fun selected(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching {
                context.getSystemService(RoleManager::class.java)
                    ?.takeIf { it.isRoleAvailable(RoleManager.ROLE_BROWSER) }
                    ?.isRoleHeld(RoleManager.ROLE_BROWSER)
            }.getOrNull()?.let { return it }
        }
        val web = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        return runCatching {
            context.packageManager.resolveActivity(web, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName == context.packageName
        }.getOrDefault(false)
    }

    fun request(context: Context,launchRole: (Intent) -> Unit): Boolean {
        val intent = if (Build.VERSION.SDK_INT >= 29) runCatching {
            context.getSystemService(RoleManager::class.java)?.takeIf { it.isRoleAvailable(RoleManager.ROLE_BROWSER) && !it.isRoleHeld(RoleManager.ROLE_BROWSER) }
                ?.createRequestRoleIntent(RoleManager.ROLE_BROWSER)
        }.getOrNull() else null
        if (intent != null && runCatching { launchRole(intent); true }.getOrDefault(false)) return true
        for (candidate in listOf(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),Intent(Settings.ACTION_SETTINGS))) {
            if (runCatching { context.startActivity(candidate); true }.getOrDefault(false)) return true
        }
        return false
    }
}
