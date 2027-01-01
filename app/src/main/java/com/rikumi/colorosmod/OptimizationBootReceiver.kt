package com.rikumi.colorosmod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

internal const val PREF_LAST_GUARDED_SYS_SERVER_PID = "opt_last_guarded_sys_server_pid"

/**
 * Re-applies user-enabled battery optimization and privacy protection toggles after a full
 * reboot or system_server soft restart so system services (DeviceIdle, GMS Chimera,
 * LocationService, FindMyPhone) cannot silently reset them back to defaults.
 */
class OptimizationBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_BOOT_COMPLETED
        ) {
            return
        }
        val appCtx = context.applicationContext
        val immediate = listOf(
            buildPersistedBatteryShell(appCtx, delayedOnly = false),
            buildPersistedPrivacyShell(appCtx, delayedOnly = false),
        ).filter { it.isNotBlank() }.joinToString("\n")
        if (immediate.isBlank()) return

        val delayed = listOf(
            buildPersistedBatteryShell(appCtx, delayedOnly = true),
            buildPersistedPrivacyShell(appCtx, delayedOnly = true),
        ).filter { it.isNotBlank() }.joinToString("\n")

        val pending = goAsync()
        Thread {
            try {
                runRoot(immediate)
                val pid = runRoot("pidof system_server 2>/dev/null")?.trim().orEmpty()
                if (pid.isNotEmpty()) {
                    appCtx.settingsPrefs().edit().putString(PREF_LAST_GUARDED_SYS_SERVER_PID, pid).apply()
                }
                if (delayed.isNotBlank()) {
                    // Run two detached delayed passes (+15s and +45s) so late-starting services
                    // (GMS Chimera, DeviceIdle, FindMyPhone) are re-guarded without holding goAsync().
                    val tag = if (intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED) "locked" else "boot"
                    val guardFile = File(appCtx.createDeviceProtectedStorageContext().cacheDir, "opt_boot_guard_$tag.sh")
                    runCatching {
                        guardFile.writeText(
                            "#!/system/bin/sh\n" +
                                "sleep 15\n$delayed\n" +
                                "sleep 30\n$delayed\n" +
                                "rm -f '${guardFile.absolutePath}'\n",
                        )
                        runRoot("sh '${guardFile.absolutePath}' </dev/null >/dev/null 2>&1 &")
                    }
                }
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/**
 * If system_server restarted recently and BOOT_COMPLETED hasn't finished delivering yet when the
 * user opens the UI, synchronously re-apply persisted optimizations once before scanning.
 */
internal fun ensurePersistedOptimizationsForCurrentSystemServer(ctx: Context) {
    val immediate = listOf(
        buildPersistedBatteryShell(ctx, delayedOnly = false),
        buildPersistedPrivacyShell(ctx, delayedOnly = false),
    ).filter { it.isNotBlank() }.joinToString("\n")
    if (immediate.isBlank()) return

    val currentPid = runRoot("pidof system_server 2>/dev/null")?.trim().orEmpty()
    if (currentPid.isEmpty()) return
    val prefs = ctx.settingsPrefs()
    val lastPid = prefs.getString(PREF_LAST_GUARDED_SYS_SERVER_PID, null)
    if (lastPid == currentPid) return

    if (runRoot(immediate) != null) {
        prefs.edit().putString(PREF_LAST_GUARDED_SYS_SERVER_PID, currentPid).apply()
    }
}
