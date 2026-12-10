package com.rikumi.colorosmod

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal object SettingsBackup {
    private const val LIMIT = 4 * 1024 * 1024

    fun encode(values: Map<String, *>): String {
        val entries = JSONObject()
        for ((key, value) in values.toSortedMap()) {
            val type = when (value) {
                is Boolean -> "boolean"
                is Int -> "int"
                is Long -> "long"
                is Float -> "float"
                is String -> "string"
                is Set<*> -> "strings"
                else -> error("Unsupported setting: $key")
            }
            entries.put(key, JSONObject().put("type", type).put("value",
                if (value is Set<*>) JSONArray(value.filterIsInstance<String>().sorted()) else value))
        }
        return JSONObject().put("format", "com.rikumi.colorosmod.settings")
            .put("version", 1).put("settings", entries).toString(2)
    }

    fun decode(input: InputStream): Map<String, Any> {
        val data = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(data.size() + count <= LIMIT) { "Settings backup is too large" }
            data.write(buffer, 0, count)
        }
        val document = JSONObject(data.toString(Charsets.UTF_8.name()))
        require(document.getString("format") == "com.rikumi.colorosmod.settings"
            && document.get("version") == 1) { "Unsupported settings backup" }
        val entries = document.getJSONObject("settings")
        require(entries.length() <= 10000) { "Too many settings" }
        return buildMap {
            for (key in entries.keys()) {
                require(key.isNotEmpty() && key.length <= 512) { "Invalid setting key" }
                val entry = entries.getJSONObject(key)
                val value = entry.get("value")
                put(key, when (entry.getString("type")) {
                    "boolean" -> { require(value is Boolean); value }
                    "int" -> {
                        require(value is Int || value is Long)
                        val number = (value as Number).toLong()
                        require(number in Int.MIN_VALUE..Int.MAX_VALUE)
                        number.toInt()
                    }
                    "long" -> { require(value is Int || value is Long); (value as Number).toLong() }
                    "float" -> { require(value is Number && value.toFloat().isFinite()); value.toFloat() }
                    "string" -> { require(value is String); value }
                    "strings" -> {
                        require(value is JSONArray)
                        buildSet { for (i in 0 until value.length()) {
                            val item = value.get(i); require(item is String); add(item)
                        } }
                    }
                    else -> error("Unsupported setting type")
                })
            }
        }
    }

    suspend fun restore(context: Context, values: Map<String, Any>) {
        val prefs = context.settingsPrefs()
        val expected = prefs.all.mapValues { (_, value) -> when (value) {
            is Set<*> -> Set::class.java
            else -> value!!.javaClass
        } } + settingValueTypes()
        for ((key, value) in values) expected[key]?.let { type ->
            require(type.isInstance(value)) { "Invalid setting type: $key" }
        }
        val fontValues = values.filterKeys { SystemFontStore.isFont(it) || it.endsWith("_source_path") }
        val editor = prefs.edit().clear()
        for ((key, value) in values - fontValues.keys) when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
        }
        check(editor.commit()) { "Cannot restore settings" }
        SettingsProvider.notifySettingsChanged(context)
        HomeControlsTileSettings.sync(context)
        for ((key, slider) in listOf("disable_rotation_suggestions" to "",
                "long_press_timeout_enabled" to "long_press_timeout_ms",
                "animation_duration_scale_enabled" to "animation_duration_scale")) {
            if (key in values) applySystemSetting(key, values[key] == true, (values[slider] as? Int) ?: 0)
        }
        SystemFontStore.enqueue {
            SystemFontStore.restoreBackup(context, fontValues, MainActivity.xposedServices.toList())
        }.await()
    }
}

@Composable
internal fun SettingsBackupRows(onImported: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun complete(success: Boolean, error: Throwable? = null) {
        busy = false
        val message = if (success) context.getString(R.string.settings_backup_success)
            else context.getString(R.string.settings_backup_failed, error?.message.orEmpty())
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    val bytes = SettingsBackup.encode(context.settingsPrefs().all).toByteArray(Charsets.UTF_8)
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }
                complete(true)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                complete(false, error)
            } finally { busy = false }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    val values = checkNotNull(context.contentResolver.openInputStream(uri)).use(SettingsBackup::decode)
                    SettingsBackup.restore(context.applicationContext, values)
                }
                onImported()
                complete(true)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                complete(false, error)
            } finally { busy = false }
        }
    }
    ArrowPreference(title = context.getString(R.string.settings_export),
        onClick = { if (!busy) export.launch("coloros-mod-settings.json") })
    SettingsItemDivider()
    ArrowPreference(title = context.getString(R.string.settings_import),
        onClick = { if (!busy) importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) })
}
