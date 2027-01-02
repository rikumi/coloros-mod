package com.rikumi.colorosmod

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class XposedConnectionStatus {
    Checking,
    ConnectionUnavailable,
    ScopeUnavailable,
    MissingScopes,
    Connected;

    val hasNotice: Boolean
        get() = this != Checking && this != Connected
}

private suspend fun readXposedConnectionStatus(context: Context): XposedConnectionStatus =
    withContext(Dispatchers.IO) {
        val services = MainActivity.xposedServices.toList()
        if (services.isEmpty()) return@withContext XposedConnectionStatus.ConnectionUnavailable

        try {
            val recommended = ScopeRequirements::class.java.classLoader!!
                .getResourceAsStream("META-INF/xposed/scope.list")?.bufferedReader()?.use { reader ->
                    reader.lineSequence().map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
                } ?: return@withContext XposedConnectionStatus.ScopeUnavailable
            val installed = recommended.filterTo(mutableSetOf()) { name ->
                if (name == "system") false else try {
                    context.packageManager.getApplicationInfo(name, 0).enabled
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                }
            }
            val selected = services.flatMap { it.scope }.toSet()
            if (ScopeRequirements.hasMissing(recommended, installed, selected)) {
                XposedConnectionStatus.MissingScopes
            } else {
                XposedConnectionStatus.Connected
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w("ColorOSMod", "Could not read Xposed scope", e)
            XposedConnectionStatus.ScopeUnavailable
        }
    }

@Composable
internal fun rememberXposedConnectionStatus(resumeRequest: Int): XposedConnectionStatus {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(XposedConnectionStatus.Checking) }
    var connectionVersion by remember { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        val observer = Runnable { scope.launch { connectionVersion++ } }
        MainActivity.scopeObservers.add(observer)
        onDispose { MainActivity.scopeObservers.remove(observer) }
    }

    LaunchedEffect(resumeRequest, connectionVersion) {
        var result = readXposedConnectionStatus(context)
        if (result == XposedConnectionStatus.ConnectionUnavailable) {
            // Binder delivery is asynchronous; an absent service is not evidence of disablement.
            status = XposedConnectionStatus.Checking
            delay(750)
            result = readXposedConnectionStatus(context)
        }
        status = result
    }
    return status
}

@Composable
internal fun ScopeWarningCard(status: XposedConnectionStatus) {
    val title = when (status) {
        XposedConnectionStatus.ConnectionUnavailable -> R.string.ui_xposed_connection_unavailable
        XposedConnectionStatus.ScopeUnavailable -> R.string.ui_xposed_scope_unavailable
        XposedConnectionStatus.MissingScopes -> R.string.ui_scope_missing
        else -> return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    val row: @Composable ColumnScope.() -> Unit = {
        SettingsCategoryRow(
            icon = null,
            title = context.getString(title),
            onClick = {
                if (!opening) {
                    opening = true
                    scope.launch {
                        try { ManagerLauncher.open(context, ManagerLauncher.Kind.XPOSED) }
                        finally { opening = false }
                    }
                }
            },
        )
    }
    if (status == XposedConnectionStatus.MissingScopes) {
        SettingsWarningCard(content = row)
    } else {
        SettingsCard(content = row)
    }
}
