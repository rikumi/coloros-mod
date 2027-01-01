package com.rikumi.colorosmod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal const val PREF_LAST_GUARDED_SYS_SERVER_PID = "opt_last_guarded_sys_server_pid"

private const val PREF_REMOVED_THIRD_PARTY_REPAIRED_V1 = "opt_removed_third_party_repaired_v1"

// Legacy 1.9.0 preference keys for removed third-party app controls.
private const val LEGACY_PREF_CLIPBOARD_PKGS = "privacy_global_clipboard_blocked_pkgs"
private const val LEGACY_PREF_WAKELOCK_PKGS = "battery_opt_wakelock_blocked_pkgs"
private const val LEGACY_PREF_BG_RESTRICT_PKGS = "battery_opt_bg_restricted_pkgs"
private const val LEGACY_PREF_SAVED_DOZE_WL = "battery_opt_saved_doze_whitelist"
private const val LEGACY_PREF_DOZE_WL_DISABLED = "battery_opt_persist_doze_wl_disabled"
private const val LEGACY_PREF_COMMERCIAL_APPLIST = "privacy_opt_persist_commercial_applist"
private const val LEGACY_PREF_COMMERCIAL_LAN = "privacy_opt_persist_commercial_lan"
private const val LEGACY_PREF_MOTION_SENSOR = "privacy_opt_persist_motion_sensor"

private val LEGACY_COMMERCIAL_PACKAGES = listOf(
    "com.tencent.mm",
    "com.tencent.mobileqq",
    "com.tencent.wework",
    "com.taobao.taobao",
    "com.taobao.idlefish",
    "com.eg.android.AlipayGphone",
    "com.autonavi.minimap",
    "com.netease.cloudmusic",
    "com.xingin.xhs",
    "com.ss.android.ugc.aweme",
    "com.jingdong.app.mall",
    "com.xunmeng.pinduoduo",
    "com.sankuai.meituan",
)

private val repairInFlight = AtomicBoolean(false)

/**
 * Self-repairs third-party app AppOps / Doze whitelist entries that may have been altered by
 * removed 1.9.0 features (especially READ_CLIPBOARD restored as MODE_DEFAULT instead of allow,
 * which breaks clipboard access for IMEs and foreground apps on ColorOS).
 */
internal fun repairRemovedThirdPartyOpsSync(ctx: Context) {
    val appCtx = ctx.applicationContext
    val prefs = appCtx.settingsPrefs()
    val hasLegacyState = prefs.contains(LEGACY_PREF_CLIPBOARD_PKGS) ||
        prefs.contains(LEGACY_PREF_WAKELOCK_PKGS) ||
        prefs.contains(LEGACY_PREF_BG_RESTRICT_PKGS) ||
        prefs.contains(LEGACY_PREF_SAVED_DOZE_WL) ||
        prefs.getBoolean(LEGACY_PREF_DOZE_WL_DISABLED, false) ||
        prefs.getBoolean(LEGACY_PREF_COMMERCIAL_APPLIST, false) ||
        prefs.getBoolean(LEGACY_PREF_COMMERCIAL_LAN, false) ||
        prefs.getBoolean(LEGACY_PREF_MOTION_SENSOR, false)
    if (prefs.getBoolean(PREF_REMOVED_THIRD_PARTY_REPAIRED_V1, false) && !hasLegacyState) {
        return
    }
    if (!repairInFlight.compareAndSet(false, true)) return
    try {
        val cmds = mutableListOf<String>()

        // Always scan third-party packages and restore any READ_CLIPBOARD stuck in default/ignore/deny.
        cmds += """
            for p in $(pm list packages -3 2>/dev/null | sed 's/^package://'); do
              cur=$(cmd appops get "${'$'}p" READ_CLIPBOARD 2>/dev/null | tr '\n' ' ')
              if echo "${'$'}cur" | grep -qE 'default|ignore|deny'; then
                cmd appops set "${'$'}p" READ_CLIPBOARD allow 2>/dev/null || true
                cmd appops set --uid "${'$'}p" READ_CLIPBOARD allow 2>/dev/null || true
              fi
            done
        """.trimIndent()

        val legacyClipboardPkgs = prefs.getStringSet(LEGACY_PREF_CLIPBOARD_PKGS, emptySet()).orEmpty()
        if (legacyClipboardPkgs.isNotEmpty()) {
            val list = legacyClipboardPkgs.joinToString(" ")
            cmds += "for p in $list; do cmd appops set \"\$p\" READ_CLIPBOARD allow 2>/dev/null || true; cmd appops set --uid \"\$p\" READ_CLIPBOARD allow 2>/dev/null || true; done"
        }

        val wakeLockPkgs = prefs.getStringSet(LEGACY_PREF_WAKELOCK_PKGS, emptySet()).orEmpty()
        if (wakeLockPkgs.isNotEmpty()) {
            val list = wakeLockPkgs.joinToString(" ")
            cmds += "for p in $list; do cmd appops set \"\$p\" WAKE_LOCK allow 2>/dev/null || true; cmd appops set --uid \"\$p\" WAKE_LOCK allow 2>/dev/null || true; done"
        }

        val bgRestrictPkgs = prefs.getStringSet(LEGACY_PREF_BG_RESTRICT_PKGS, emptySet()).orEmpty()
        if (bgRestrictPkgs.isNotEmpty()) {
            val list = bgRestrictPkgs.joinToString(" ")
            cmds += "for p in $list; do cmd appops set \"\$p\" RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true; cmd appops set --uid \"\$p\" RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true; done"
        }

        val savedDozeWl = prefs.getStringSet(LEGACY_PREF_SAVED_DOZE_WL, emptySet()).orEmpty()
        if (savedDozeWl.isNotEmpty()) {
            val list = savedDozeWl.joinToString(" ")
            cmds += "for p in $list; do dumpsys deviceidle whitelist \"+\$p\" 2>/dev/null || true; done"
        }

        val commercialList = LEGACY_COMMERCIAL_PACKAGES.joinToString(" ")
        if (prefs.getBoolean(LEGACY_PREF_COMMERCIAL_APPLIST, false)) {
            cmds += "for p in $commercialList; do pm path \"\$p\" >/dev/null 2>&1 && { cmd appops set \"\$p\" GET_INSTALLED_APPS allow 2>/dev/null || true; cmd appops set --uid \"\$p\" GET_INSTALLED_APPS allow 2>/dev/null || true; }; done"
        }
        if (prefs.getBoolean(LEGACY_PREF_COMMERCIAL_LAN, false)) {
            cmds += "for p in $commercialList; do pm path \"\$p\" >/dev/null 2>&1 && { cmd appops set \"\$p\" ACCESS_LOCAL_NETWORK allow 2>/dev/null || true; cmd appops set --uid \"\$p\" ACCESS_LOCAL_NETWORK allow 2>/dev/null || true; }; done"
        }
        if (prefs.getBoolean(LEGACY_PREF_MOTION_SENSOR, false)) {
            cmds += "for p in $commercialList; do pm path \"\$p\" >/dev/null 2>&1 && { cmd appops set \"\$p\" DIRECTION_SENSORS allow 2>/dev/null || true; cmd appops set --uid \"\$p\" DIRECTION_SENSORS allow 2>/dev/null || true; }; done"
        }

        val ok = runRoot(cmds.joinToString("\n")) != null
        if (ok) {
            prefs.edit()
                .remove(LEGACY_PREF_CLIPBOARD_PKGS)
                .remove(LEGACY_PREF_WAKELOCK_PKGS)
                .remove(LEGACY_PREF_BG_RESTRICT_PKGS)
                .remove(LEGACY_PREF_SAVED_DOZE_WL)
                .remove(LEGACY_PREF_DOZE_WL_DISABLED)
                .remove(LEGACY_PREF_COMMERCIAL_APPLIST)
                .remove(LEGACY_PREF_COMMERCIAL_LAN)
                .remove(LEGACY_PREF_MOTION_SENSOR)
                .putBoolean(PREF_REMOVED_THIRD_PARTY_REPAIRED_V1, true)
                .apply()
        }
    } finally {
        repairInFlight.set(false)
    }
}

internal fun repairRemovedThirdPartyOpsAsync(ctx: Context) {
    val appCtx = ctx.applicationContext
    Thread { repairRemovedThirdPartyOpsSync(appCtx) }.start()
}

/**
 * Re-applies user-enabled battery optimization and privacy protection toggles after a full
 * reboot or system_server soft restart, and runs one-time self-repair after package updates.
 */
class OptimizationBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        val appCtx = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                repairRemovedThirdPartyOpsSync(appCtx)
                if (action == Intent.ACTION_MY_PACKAGE_REPLACED) return@Thread

                val immediate = listOf(
                    buildPersistedBatteryShell(appCtx, delayedOnly = false),
                    buildPersistedPrivacyShell(appCtx, delayedOnly = false),
                ).filter { it.isNotBlank() }.joinToString("\n")
                if (immediate.isBlank()) return@Thread

                val delayed = listOf(
                    buildPersistedBatteryShell(appCtx, delayedOnly = true),
                    buildPersistedPrivacyShell(appCtx, delayedOnly = true),
                ).filter { it.isNotBlank() }.joinToString("\n")

                runRoot(immediate)
                val pid = runRoot("pidof system_server 2>/dev/null")?.trim().orEmpty()
                if (pid.isNotEmpty()) {
                    appCtx.settingsPrefs().edit().putString(PREF_LAST_GUARDED_SYS_SERVER_PID, pid).apply()
                }
                if (delayed.isNotBlank()) {
                    val tag = if (action == Intent.ACTION_LOCKED_BOOT_COMPLETED) "locked" else "boot"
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
    repairRemovedThirdPartyOpsSync(ctx)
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
