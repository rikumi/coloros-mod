package com.rikumi.colorosmod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

internal object MonetBlack {
    const val KEY = "system_monet_oled_black"
    private fun preferences(context: Context) = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("monet_black", Context.MODE_PRIVATE)
    fun enabled(context: Context) = preferences(context).getBoolean(KEY, false)
    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    /** Lightweight heuristic: native Monet neutral1_800 is never pure black unless overridden. */
    fun looksActiveInResources(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        return runCatching {
            val res = context.resources
            val id = res.getIdentifier("system_neutral1_800", "color", "android")
            if (id == 0) return false
            res.getColor(id, null) == android.graphics.Color.BLACK
        }.getOrDefault(false)
    }

    /** Query OMS directly to reconcile desynced UI state (e.g. leftover overlay from an earlier failed enable). */
    fun queryOmsActive(context: Context): Boolean? {
        if (Build.VERSION.SDK_INT < 34) return null
        val apk = context.applicationInfo.sourceDir
        val command = "CLASSPATH=${quote(apk)} /system/bin/app_process /system/bin " +
            "com.rikumi.colorosmod.MonetBlackCommand status"
        return runCatching {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            try {
                if (!process.waitFor(15, TimeUnit.SECONDS)) return null
                val output = process.inputStream.readNBytes(4096).toString(Charsets.UTF_8)
                if (process.exitValue() != 0) return null
                val line = output.lineSequence().firstOrNull { it.startsWith("MONET_BLACK_STATUS:") } ?: return null
                when (line.substringAfter("MONET_BLACK_STATUS:").trim()) {
                    "enabled" -> true
                    "disabled" -> false
                    else -> null
                }
            } finally { process.destroy() }
        }.getOrNull()
    }

    fun syncStoredState(context: Context, active: Boolean) {
        preferences(context).edit().putBoolean(KEY, active).commit()
    }

    @Synchronized
    fun apply(context: Context, enabled: Boolean) {
        check(Build.VERSION.SDK_INT >= 34) { "Android 14 or newer required" }
        val apk = context.applicationInfo.sourceDir
        val operation = if (enabled) "enable" else "disable"
        val command = "CLASSPATH=${quote(apk)} /system/bin/app_process /system/bin " +
            "com.rikumi.colorosmod.MonetBlackCommand $operation ${quote(apk)}"
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        try {
            check(process.waitFor(90, TimeUnit.SECONDS)) { "Root command timed out" }
            val output = process.inputStream.readNBytes(8192).toString(Charsets.UTF_8)
            check(process.exitValue() == 0 && output.lineSequence().any { it.trim() == "MONET_BLACK_OK" }) {
                output.lineSequence().firstOrNull { it.startsWith("MONET_BLACK_ERROR:") }
                    ?: output.trim().takeLast(400).ifBlank { "Root command failed" }
            }
            check(preferences(context).edit().putBoolean(KEY, enabled).commit()) { "Cannot save Monet setting" }
        } finally { process.destroy() }
    }
    fun resume(context: Context) {
        if (enabled(context)) apply(context, true)
    }
}

class MonetBlackBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val monetEnabled = MonetBlack.enabled(context)
        val usbEnhanceEnabled = context.settingsPrefs()
            .getBoolean(com.rikumi.colorosmod.hooks.DeviceRightsHooks.KEY_HIDE_DEV_USB_DEBUG, false)
        if (!monetEnabled && !usbEnhanceEnabled) return
        val result = goAsync()
        Thread {
            try {
                if (monetEnabled) MonetBlack.resume(context.applicationContext)
                if (usbEnhanceEnabled) UsbDebugEnhanceManager.ensure(context.applicationContext)
            }
            catch (error: Exception) { android.util.Log.e("MonetBlack", "Cannot restore boot settings", error) }
            finally { result.finish() }
        }.start()
    }
}

@Composable
internal fun MonetBlackPreference(ctx: Context, onChanged: () -> Unit) {
    val context = ctx.applicationContext
    val scope = rememberCoroutineScope()
    var checked by remember { mutableStateOf(MonetBlack.enabled(context)) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!checked && MonetBlack.looksActiveInResources(context)) {
            val active = withContext(Dispatchers.IO) { MonetBlack.queryOmsActive(context) }
            if (active == true) {
                withContext(Dispatchers.IO) { MonetBlack.syncStoredState(context, true) }
                checked = true
            }
        }
    }
    SettingsSwitchPreference(
        title = context.getString(R.string.ui_system_monet_oled_black),
        developerConfirmedSubtitle = context.getString(R.string.ui_system_monet_oled_black_subtitle),
        enabled = !busy,
        checked = checked,
        onCheckedChange = { target ->
            if (!busy) {
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { MonetBlack.apply(context, target) }
                        checked = target
                        onChanged()
                    } catch (error: Exception) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        Toast.makeText(context, context.getString(R.string.ui_system_monet_oled_black_failed, error.message), Toast.LENGTH_LONG).show()
                    } finally { busy = false }
                }
            }
        },
    )
}
