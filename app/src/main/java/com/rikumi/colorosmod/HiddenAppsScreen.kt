package com.rikumi.colorosmod

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.util.Base64
import android.widget.Toast
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.theme.COUITheme

private data class HiddenAppEntry(val component: String, val name: String, val icon: Bitmap?, val safeHidden: Boolean = false)

private fun drawableToBitmap(drawable: Drawable, size: Int = 96): Bitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(Canvas(bitmap))
    return bitmap
}

private fun loadArchivePackageEntry(context: Context, key: String, pkg: String): HiddenAppEntry? {
    val pm = context.packageManager
    val escaped = "'" + pkg.replace("'", "'\\''") + "'"
    val apkPath = runRoot("pm path $escaped")?.lineSequence()
        ?.map { it.trim() }
        ?.firstOrNull { it.startsWith("package:") }
        ?.removePrefix("package:")
        ?.takeIf { it.isNotBlank() } ?: return null
    return runCatching {
        @Suppress("DEPRECATION")
        val pkgInfo = pm.getPackageArchiveInfo(apkPath, 0) ?: return null
        val appInfo = pkgInfo.applicationInfo ?: return null
        appInfo.sourceDir = apkPath
        appInfo.publicSourceDir = apkPath
        val label = appInfo.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
        val icon = runCatching { drawableToBitmap(appInfo.loadIcon(pm)) }.getOrNull()
        HiddenAppEntry(key, label, icon)
    }.getOrNull()
}

private fun loadPackageEntry(context: Context, key: String, pkg: String): HiddenAppEntry {
    val pm = context.packageManager
    return runCatching {
        @Suppress("DEPRECATION")
        val info = pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        val label = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
        val icon = runCatching { drawableToBitmap(info.loadIcon(pm)) }.getOrNull()
        HiddenAppEntry(key, label, icon)
    }.getOrElse {
        loadArchivePackageEntry(context, key, pkg) ?: HiddenAppEntry(key, pkg, null)
    }
}

private fun appEntry(context: Context, component: String, packageBased: Boolean = false): HiddenAppEntry {
    if (packageBased) {
        val pkg = ComponentName.unflattenFromString(component)?.packageName ?: component
        return loadPackageEntry(context, component, pkg)
    }
    val cn = ComponentName.unflattenFromString(component)
        ?: return loadPackageEntry(context, component, component)
    val pm = context.packageManager
    val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
    return runCatching {
        @Suppress("DEPRECATION")
        val info = pm.getActivityInfo(cn, flags)
        val rawLabel = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() && it != cn.className && it != component }
        val appLabel = info.applicationInfo?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
        val icon = runCatching { drawableToBitmap(info.loadIcon(pm)) }.getOrNull()
            ?: runCatching { info.applicationInfo?.let { drawableToBitmap(it.loadIcon(pm)) } }.getOrNull()
        if (rawLabel != null && icon != null) {
            HiddenAppEntry(component, rawLabel, icon)
        } else {
            val fallback = loadPackageEntry(context, component, cn.packageName)
            HiddenAppEntry(component, rawLabel ?: appLabel ?: fallback.name, icon ?: fallback.icon)
        }
    }.getOrElse {
        loadPackageEntry(context, component, cn.packageName)
    }
}

private fun readLauncherApps(context: Context): List<HiddenAppEntry> {
    fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
    val user = android.os.Process.myUid() / 100000
    val output = runRoot("CLASSPATH=${quote(context.applicationInfo.sourceDir)} /system/bin/app_process /system/bin " +
        "com.rikumi.colorosmod.HiddenAppsQueryCommand $user") ?: error(context.getString(R.string.ui_cannot_read_apps))
    val json = output.lineSequence().firstOrNull { it.startsWith("HIDDEN_APPS_QUERY:") }
        ?.removePrefix("HIDDEN_APPS_QUERY:") ?: error(context.getString(R.string.ui_cannot_read_hidden_state))
    val array = org.json.JSONArray(json)
    val apps = (0 until array.length()).map { index ->
        val entry = array.getJSONObject(index)
        val component = entry.getString("component")
        val rawName = entry.getString("name")
        val rawIcon = entry.optString("icon").takeIf { it.isNotEmpty() }?.let {
            val bytes = Base64.decode(it, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
        val fallback = if (rawIcon == null || rawName.isBlank() || rawName == component) {
            appEntry(context, component, packageBased = false)
        } else null
        HiddenAppEntry(
            component = component,
            name = rawName.takeIf { it.isNotBlank() && it != component } ?: fallback?.name ?: rawName,
            icon = rawIcon ?: fallback?.icon,
            safeHidden = entry.getBoolean("safeHidden"),
        )
    }.distinctBy { it.component }
    val collator = Collator.getInstance(context.resources.configuration.locales[0])
    return apps.sortedWith { a, b ->
        val result = collator.compare(a.name, b.name)
        if (result == 0) a.component.compareTo(b.component) else result
    }
}

private fun readNavigationApps(context: Context, includeSystem: Boolean = false): List<HiddenAppEntry> {
    val output = runRoot("cmd package list packages ${if (includeSystem) "" else "-3"} --user current") ?: error(context.getString(R.string.ui_cannot_read_apps))
    val collator = Collator.getInstance(context.resources.configuration.locales[0])
    return output.lineSequence().map { it.trim() }.filter { it.startsWith("package:") }
        .map { appEntry(context, it.removePrefix("package:"), true) }.distinctBy { it.component }
        .sortedWith { a, b ->
            val result = collator.compare(a.name, b.name)
            if (result == 0) a.component.compareTo(b.component) else result
        }.toList()
}

private fun readRootEnvSelectableApps(context: Context): List<HiddenAppEntry> {
    val pm = context.packageManager
    val packages = linkedSetOf<String>()
    @Suppress("DEPRECATION")
    val installed = runCatching { pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES) }.getOrDefault(emptyList())
    for (app in installed) {
        val isPureSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0 && (app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        if (isPureSystem) continue
        val hasApk = (app.flags and ApplicationInfo.FLAG_INSTALLED) != 0 || (app.sourceDir != null && File(app.sourceDir).isFile)
        if (hasApk) packages.add(app.packageName)
    }
    runRoot("cmd package list packages -3 --user current")?.lineSequence()
        ?.map { it.trim() }
        ?.filter { it.startsWith("package:") }
        ?.forEach { packages.add(it.removePrefix("package:")) }
    packages.add(context.packageName)
    val collator = Collator.getInstance(context.resources.configuration.locales[0])
    return packages.map { appEntry(context, it, packageBased = true) }.sortedWith { a, b ->
        val result = collator.compare(a.name, b.name)
        if (result == 0) a.component.compareTo(b.component) else result
    }
}

@Composable
internal fun HiddenAppsScreen(
    context: Context,
    onBack: () -> Unit,
    navigationApplications: Boolean = false,
    fontApplications: Boolean = false,
    rootEnvApps: Boolean = false,
) {
    val preferences = remember(context) { context.settingsPrefs() }
    val packageBased = navigationApplications || fontApplications || rootEnvApps
    val packagesKey = when {
        fontApplications -> SystemFontMounts.PACKAGES
        navigationApplications -> AppNavigationSettings.PACKAGES
        rootEnvApps -> RootEnvironmentApps.PACKAGES
        else -> HiddenLauncherApps.COMPONENTS
    }
    var initialized by remember(packagesKey, rootEnvApps) {
        mutableStateOf(!rootEnvApps || preferences.contains(packagesKey))
    }
    var hidden by remember(packagesKey) {
        mutableStateOf(
            when {
                fontApplications -> SystemFontMounts.applications(context)
                navigationApplications -> AppNavigationSettings.applications(preferences).toSet()
                else -> preferences.getStringSet(packagesKey, emptySet()).orEmpty().toSet()
            }
        )
    }
    var picking by remember { mutableStateOf(false) }
    var showSystemApplications by remember(picking) { mutableStateOf(false) }
    var choices by remember { mutableStateOf<List<HiddenAppEntry>?>(null) }
    var entries by remember(packagesKey) { mutableStateOf<List<HiddenAppEntry>?>(null) }
    val listState = rememberLazyListState()
    val listScroll = rememberSettingsListScroll(listState)
    fun save(components: Set<String>, autoEnable: Boolean = false) {
        val editor = preferences.edit().putStringSet(packagesKey, components)
        if (autoEnable && !navigationApplications && !fontApplications) {
            editor.putBoolean(if (rootEnvApps) RootEnvironmentApps.ENABLED else HiddenLauncherApps.ENABLED, true)
        }
        if (editor.commit()) {
            hidden = components
            if (fontApplications) SystemFontMounts.applicationsChanged(context)
            SettingsProvider.notifySettingsChanged(context)
        } else Toast.makeText(context, context.getString(R.string.ui_save_failed), Toast.LENGTH_SHORT).show()
    }
    BackHandler(enabled = picking) { picking = false }
    LaunchedEffect(packagesKey, rootEnvApps) {
        if (rootEnvApps && !preferences.contains(packagesKey)) {
            val defaults = withContext(Dispatchers.IO) {
                RootEnvironmentApps.ensureInitialized(context, preferences)
            }
            hidden = defaults
            initialized = true
            SettingsProvider.notifySettingsChanged(context)
        }
    }
    LaunchedEffect(hidden, initialized) {
        if (!initialized) {
            entries = null
            return@LaunchedEffect
        }
        entries = withContext(Dispatchers.IO) {
            val collator = Collator.getInstance(context.resources.configuration.locales[0])
            hidden.map { appEntry(context, it, packageBased) }.sortedWith { a, b ->
                val result = collator.compare(a.name, b.name)
                if (result == 0) a.component.compareTo(b.component) else result
            }
        }
    }
    LaunchedEffect(picking, showSystemApplications) {
        listState.scrollToItem(0)
        if (picking) {
            choices = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    when {
                        rootEnvApps -> readRootEnvSelectableApps(context)
                        navigationApplications || fontApplications -> readNavigationApps(context, includeSystem = fontApplications && showSystemApplications)
                        else -> readLauncherApps(context)
                    }
                }
            }
            choices = result.getOrDefault(emptyList())
            if (result.isFailure) Toast.makeText(context, context.getString(R.string.ui_read_apps_failed), Toast.LENGTH_SHORT).show()
        }
    }
    Scaffold(topBar = {
        SettingsTopAppBar(
            title = if (picking) context.getString(R.string.ui_select_apps) else context.getString(
                when {
                    fontApplications -> R.string.ui_system_font_mount_apps
                    navigationApplications -> R.string.ui_navigation_apps
                    rootEnvApps -> R.string.ui_hide_root_env
                    else -> R.string.ui_fully_hidden_apps
                }
            ),
            scrollBehavior = listScroll.appBar,
            navigationIcon = {
                IconButton(onClick = { if (picking) picking = false else onBack() }) {
                    Icon(COUIIcons.Back, context.getString(R.string.ui_back), tint = COUITheme.colorScheme.onSurface, modifier = Modifier.size(SETTINGS_BACK_ICON))
                }
            },
            actions = {
                if (!picking) BasicText(context.getString(R.string.ui_add), style = COUITheme.textStyles.body1.copy(color = COUITheme.colorScheme.primary),
                    modifier = Modifier.clickable { picking = true }.padding(horizontal = 12.dp, vertical = 10.dp))
                if (picking && fontApplications) {
                    BasicText(context.getString(if (showSystemApplications) R.string.ui_font_hide_system else R.string.ui_font_show_system),
                        style = COUITheme.textStyles.body1.copy(color = COUITheme.colorScheme.primary),
                        modifier = Modifier.clickable { showSystemApplications = !showSystemApplications }
                            .padding(horizontal = 12.dp, vertical = 10.dp))
                } else RestartMenu(context)
            },
        )
    }) { padding ->
        SettingsLazyColumn(scroll = listScroll, modifier = Modifier.fillMaxSize().padding(padding)) {
            item { Spacer(Modifier.height(12.dp)) }
            if (fontApplications) item { SettingsSmallTitle(context.getString(if (!picking) R.string.ui_system_font_mount_apps
                else if (showSystemApplications) R.string.ui_font_all_apps else R.string.ui_non_system_apps)) }
            if (navigationApplications) item { SettingsSmallTitle(context.getString(if (picking) R.string.ui_non_system_apps else R.string.ui_navigation_apps)) }
            if (rootEnvApps) item { SettingsSmallTitle(context.getString(if (picking) R.string.ui_non_system_apps else R.string.ui_hide_root_env_apps_list)) }
            val current = if (picking) choices?.filter { it.component !in hidden } else entries
            when {
                current == null -> item { SettingsSmallTitle(context.getString(R.string.ui_loading)) }
                current.isEmpty() -> item { SettingsSmallTitle(context.getString(R.string.ui_no_apps)) }
                else -> {
                    val groups = if (picking) listOf(
                        null to current.filter { !it.safeHidden },
                        context.getString(R.string.ui_safe_hidden) to current.filter { it.safeHidden },
                    ) else listOf(null to current)
                    groups.forEach { (title, apps) ->
                        if (apps.isNotEmpty()) {
                            if (title != null) item { SettingsSmallTitle(title) }
                            itemsIndexed(apps, key = { _, app -> app.component }) { index, app ->
                                SettingsCardRow(first = index == 0, last = index == apps.lastIndex) {
                                    if (index > 0) SettingsItemDivider()
                                    HiddenAppRow(app, picking,
                                        removeLabel = context.getString(if (navigationApplications || fontApplications) R.string.ui_remove_app else R.string.ui_unhide),
                                        onAdd = { save(hidden + app.component, autoEnable = true); picking = false },
                                        onRemove = { save(hidden - app.component) },
                                        onOpen = {
                                            val launch = if (packageBased) context.packageManager.getLaunchIntentForPackage(app.component)
                                            else ComponentName.unflattenFromString(app.component)?.let {
                                                android.content.Intent(android.content.Intent.ACTION_MAIN)
                                                    .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                                                    .setComponent(it).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            if (launch == null || runCatching { context.startActivity(launch); true }.getOrDefault(false).not())
                                                Toast.makeText(context, context.getString(R.string.ui_cannot_open_app), Toast.LENGTH_SHORT).show()
                                        }, packageName = if (packageBased) app.component else ComponentName.unflattenFromString(app.component)?.packageName)
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun HiddenAppRow(app: HiddenAppEntry, picking: Boolean, removeLabel: String, onAdd: () -> Unit, onRemove: () -> Unit, onOpen: () -> Unit, packageName: String?) {
    var expanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Box {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable { if (picking) onAdd() else expanded = true }
            .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically) {
            app.icon?.let { Image(it.asImageBitmap(), null, Modifier.size(32.dp).clip(RoundedCornerShape(8.dp))) }
                ?: Box(Modifier.size(32.dp).background(COUITheme.colorScheme.onSurfaceVariantSummary, RoundedCornerShape(8.dp)))
            BasicText(app.name,
                style = COUITheme.textStyles.body1.copy(color = COUITheme.colorScheme.onSurface),
                modifier = Modifier.padding(start = 12.dp).weight(1f))
        }
        SettingsRowActionMenu(expanded = expanded, onDismiss = { expanded = false },
            items = listOf(
                ActionMenuItem(context.getString(R.string.ui_open), onOpen),
                ActionMenuItem(context.getString(R.string.ui_app_info)) {
                    val intent = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", packageName, null))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (runCatching { context.startActivity(intent) }.isFailure)
                        Toast.makeText(context, context.getString(R.string.ui_cannot_open_app_info), Toast.LENGTH_SHORT).show()
                },
                ActionMenuItem(removeLabel, onRemove),
            ))
    }
}
