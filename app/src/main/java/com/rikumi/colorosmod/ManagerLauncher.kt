package com.rikumi.colorosmod

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex

/** Open installed manager apps or the connected framework's parasitic manager. */
internal object ManagerLauncher {
    enum class Kind { ROOT, XPOSED }

    private enum class Bridge(val managerPackage: String) {
        VECTOR("org.matrix.vector.manager"),
        LSPOSED("org.lsposed.manager"),
    }
    private enum class Result { REQUESTED, NO_ENTRY, ROOT_DENIED, FAILED, TIMEOUT }

    private val rootPackages = listOf(
        "me.weishu.kernelsu",
        "com.rifsxd.ksunext",
        "com.sukisu.ultra",
        "com.sukisu.ultra.pr",
        "com.topjohnwu.magisk",
        "me.bmax.apatch",
    )
    private val launchInProgress = Mutex()

    suspend fun open(context: Context, kind: Kind) {
        if (!launchInProgress.tryLock()) return
        try {
            openManager(context, kind)
        } finally {
            launchInProgress.unlock()
        }
    }

    private suspend fun openManager(context: Context, kind: Kind) = withContext(Dispatchers.Main) {
        val framework = if (kind == Kind.XPOSED) withContext(Dispatchers.IO) { connectedFramework() } else null
        val packages = when {
            kind == Kind.ROOT -> rootPackages
            framework != null -> listOf(framework.managerPackage)
            else -> Bridge.entries.map { it.managerPackage }
        }
        val installedResult = launchInstalledManager(context, packages)
        if (installedResult == Result.REQUESTED) return@withContext

        val result = if (framework != null) {
            withContext(Dispatchers.IO) { launchBridge(framework) }
        } else {
            installedResult
        }
        val message = when (result) {
            Result.REQUESTED -> R.string.ui_manager_request_sent
            Result.NO_ENTRY -> if (kind == Kind.XPOSED) R.string.ui_xposed_manager_no_entry
                else R.string.ui_manager_no_entry
            Result.ROOT_DENIED -> R.string.ui_root_denied
            Result.FAILED -> if (framework == null) R.string.ui_manager_launch_failed
                else R.string.ui_manager_bridge_failed
            Result.TIMEOUT -> R.string.ui_manager_launch_timeout
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    private fun launchInstalledManager(context: Context, packages: List<String>): Result {
        var result = Result.NO_ENTRY
        for (pkg in packages) {
            when (launchApp(context, pkg)) {
                Result.REQUESTED -> return Result.REQUESTED
                Result.FAILED -> result = Result.FAILED
                else -> continue
            }
        }
        return result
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
        // Only fall back to the fixed entry point of the connected framework.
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
