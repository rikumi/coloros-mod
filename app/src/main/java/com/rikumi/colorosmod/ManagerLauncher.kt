package com.rikumi.colorosmod

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex

/** Discover normal launchers without root. Only the user-selected framework bridge can ask for su. */
internal object ManagerLauncher {
    enum class Kind(val title: Int) {
        ROOT(R.string.ui_open_root_manager),
        XPOSED(R.string.ui_open_xposed_manager),
    }

    private enum class Bridge { VECTOR, LSPOSED }
    private data class Entry(
        val id: String,
        val title: String,
        val packageName: String? = null,
        val bridge: Bridge? = null,
    )
    private enum class Result { REQUESTED, NO_ENTRY, ROOT_DENIED, FAILED, TIMEOUT }

    private val rootPackages = setOf(
        "me.weishu.kernelsu",
        "com.rifsxd.ksunext",
        "com.sukisu.ultra",
        "com.sukisu.ultra.pr",
        "com.topjohnwu.magisk",
        "me.bmax.apatch",
    )
    private const val VECTOR_PACKAGE = "org.matrix.vector.manager"
    private const val LSPOSED_PACKAGE = "org.lsposed.manager"
    private val xposedPackages = setOf(VECTOR_PACKAGE, LSPOSED_PACKAGE)

    private val launchInProgress = Mutex()

    suspend fun open(context: Context, kind: Kind) {
        if (!launchInProgress.tryLock()) return
        try {
            chooseAndLaunch(context, kind)
        } finally {
            launchInProgress.unlock()
        }
    }

    private suspend fun chooseAndLaunch(context: Context, kind: Kind) = withContext(Dispatchers.Main) {
        val prefs = context.getSharedPreferences("manager_launcher", Context.MODE_PRIVATE)
        val preferred = prefs.getString(kind.name, null)
        val (apps, framework) = withContext(Dispatchers.IO) {
            visibleLaunchers(context) to connectedFramework()
        }
        val known = if (kind == Kind.ROOT) rootPackages else xposedPackages
        val options = apps.filter { it.packageName?.let(known::contains) == true || it.id == preferred }.toMutableList()
        if (kind == Kind.XPOSED) {
            options += Entry("bridge:vector", context.getString(R.string.ui_manager_vector_bridge),
                bridge = Bridge.VECTOR)
            options += Entry("bridge:lsposed", context.getString(R.string.ui_manager_lsposed_bridge),
                bridge = Bridge.LSPOSED)
        }
        val ordered = options.sortedByDescending {
            when {
                it.id == preferred -> 2
                framework != null && it.id in (if (framework == Bridge.VECTOR)
                    setOf(VECTOR_PACKAGE, "bridge:vector") else setOf(LSPOSED_PACKAGE, "bridge:lsposed")) -> 1
                else -> 0
            }
        }
        val other = context.getString(R.string.ui_manager_choose_app)
        val selectedIndex = choose(context, kind.title, ordered.map { it.title } + other)
            ?: return@withContext
        val selected = if (selectedIndex < ordered.size) ordered[selectedIndex] else {
            if (apps.isEmpty()) {
                Toast.makeText(context, R.string.ui_manager_no_entry, Toast.LENGTH_SHORT).show()
                return@withContext
            }
            val index = choose(context, R.string.ui_manager_choose_app, apps.map { it.title })
                ?: return@withContext
            apps[index]
        }
        val result = if (selected.bridge != null) {
            withContext(Dispatchers.IO) { launchBridge(selected.bridge) }
        } else {
            launchApp(context, checkNotNull(selected.packageName))
        }
        if (result == Result.REQUESTED) {
            prefs.edit().putString(kind.name, selected.id).apply()
        }
        val message = when (result) {
            Result.REQUESTED -> if (selected.bridge == null) null else R.string.ui_manager_request_sent
            Result.NO_ENTRY -> R.string.ui_manager_no_entry
            Result.ROOT_DENIED -> R.string.ui_root_denied
            Result.FAILED -> if (selected.bridge == null) R.string.ui_manager_launch_failed
                else R.string.ui_manager_bridge_failed
            Result.TIMEOUT -> R.string.ui_manager_launch_timeout
        }
        message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    private fun visibleLaunchers(context: Context): List<Entry> {
        // AndroidManifest already declares visibility for MAIN/LAUNCHER.
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .mapNotNull { activity ->
                val info = activity.activityInfo ?: return@mapNotNull null
                val pkg = info.packageName
                if (!info.exported || !info.enabled || !info.applicationInfo.enabled || pkg == context.packageName) return@mapNotNull null
                Entry(pkg, "${activity.loadLabel(pm)} · $pkg", packageName = pkg)
            }
            .distinctBy { it.id }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    private fun connectedFramework(): Bridge? = MainActivity.xposedServices.mapNotNull { service ->
        // Binder can die between taking the set snapshot and reading the framework name.
        val name = runCatching { service.frameworkName }.getOrNull() ?: return@mapNotNull null
        when {
            name.contains("Vector", ignoreCase = true) -> Bridge.VECTOR
            name.contains("LSPosed", ignoreCase = true) -> Bridge.LSPOSED
            else -> null
        }
    }.distinct().singleOrNull()

    private suspend fun choose(context: Context, title: Int, entries: List<String>): Int? =
        suspendCancellableCoroutine { continuation ->
            val dialog = AlertDialog.Builder(context)
                .setTitle(title)
                .setItems(entries.toTypedArray()) { _, index ->
                    if (continuation.isActive) continuation.resume(index)
                }
                .setNegativeButton(R.string.ui_cancel, null)
                .setOnDismissListener {
                    if (continuation.isActive) continuation.resume(null)
                }
                .create()
            continuation.invokeOnCancellation {
                android.os.Handler(context.mainLooper).post { dialog.dismiss() }
            }
            if (continuation.isActive) {
                try {
                    dialog.show()
                } catch (_: android.view.WindowManager.BadTokenException) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }

    private fun launchApp(context: Context, pkg: String): Result {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return Result.NO_ENTRY
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Result.REQUESTED
        } catch (_: ActivityNotFoundException) {
            Result.NO_ENTRY
        } catch (_: SecurityException) {
            Result.FAILED
        }
    }

    private fun launchBridge(bridge: Bridge): Result {
        // These are fixed upstream entry points, not shell strings constructed from a user/app choice.
        val command = when (bridge) {
            Bridge.VECTOR -> {
                // Don't send the Intent to an unmodified Shell when official Vector isn't installed.
                val dir = "/data/adb/modules/zygisk_vector"
                "if [ ! -f $dir/module.prop ] || [ -e $dir/disable ] || [ -e $dir/remove ]; " +
                    "then exit 66; fi; am start -W -c org.matrix.vector.manager.LAUNCH_MANAGER " +
                    "com.android.shell/.BugreportWarningActivity"
            }
            Bridge.LSPOSED -> {
                val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    "android.telephony.action.SECRET_CODE" else "android.provider.Telephony.SECRET_CODE"
                "am broadcast -a $action -d android_secret_code://5776733 android"
            }
        }
        return runRootBridge(command, bridge)
    }

    private fun runRootBridge(command: String, bridge: Bridge): Result {
        val process = try {
            ProcessBuilder("su", "-c", "test \"\$(id -u)\" = 0 || exit 77; $command")
                .redirectErrorStream(true).start()
        } catch (_: java.io.IOException) {
            return Result.ROOT_DENIED
        } catch (_: SecurityException) {
            return Result.ROOT_DENIED
        }
        return try {
            if (!process.waitFor(12, TimeUnit.SECONDS)) return Result.TIMEOUT
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val exit = process.exitValue()
            when {
                exit == 66 -> Result.NO_ENTRY
                exit == 77 || (exit != 0 && output.contains("permission denied", ignoreCase = true)
                    && !output.contains("SecurityException")) -> Result.ROOT_DENIED
                exit != 0 || bridgeError.containsMatchIn(output) -> Result.FAILED
                bridge == Bridge.VECTOR && !output.contains("Status: ok", ignoreCase = true) -> Result.FAILED
                bridge == Bridge.LSPOSED && !output.contains("Broadcast completed", ignoreCase = true) -> Result.FAILED
                // Starting Shell/broadcasting doesn't prove the framework actually displayed its UI.
                else -> Result.REQUESTED
            }
        } catch (_: java.io.IOException) {
            Result.FAILED
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            Result.FAILED
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private val bridgeError = Regex(
        "(?im)^\\s*(Error(?: type \\d+)?\\s*:|Exception occurred|Security exception|Status: (?!ok\\b))",
    )
}
