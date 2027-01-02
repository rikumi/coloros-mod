package com.rikumi.colorosmod

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.Base64
import android.util.Xml
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.text.Collator

internal const val SYSTEM_KEEPALIVE_APPS_ID = "system_keepalive_apps"

private const val PREF_KEEPALIVE_MODIFIED = "system_keepalive_config_modified"

// Battery.apk (Lo11.a / Lo11.q) reads via OplusSettings.readConfig(ctx, "/data/oplus/os/config/sys_hide_prohibit_app_list.xml", 0),
// which resolves under /data/oplus/os/ to the double-prefixed path, while also mirroring the direct path.
private const val KEEPALIVE_PRIMARY_XML_PATH =
    "/data/oplus/os/data/oplus/os/config/sys_hide_prohibit_app_list.xml"
private const val KEEPALIVE_MIRROR_XML_PATH =
    "/data/oplus/os/config/sys_hide_prohibit_app_list.xml"
private const val ALLOW_PROHIBIT_XML_PATH =
    "/data/oplus/os/battery/allow_prohibit_app.xml"
private const val BLACK_HANS_DYNAMIC_XML_PATH =
    "/data/oplus/os/bpm/blackHansDynamic.xml"
private const val BPM_WHITELIST_XML_PATH =
    "/data/oplus/os/bpm/bpm.xml"

private const val KEEPALIVE_BACKUP_FILENAME = "sys_hide_prohibit_app_list.xml"
private const val KEEPALIVE_BACKUP_MAX_BYTES = 1024 * 1024
private const val DEFAULT_CONFIG_VERSION = 20250903
private const val DOWNGRADE_TRIGGER_VERSION = -1

private val PRESET_KEEPALIVE_COMMENTS = linkedMapOf(
    "com.tencent.mm" to "微信",
    "com.tencent.wework" to "企业微信标准版",
    "com.tencent.weworkenterprise" to "企业微信私有部署版",
    "com.tencent.mobileqq" to "QQ",
    "com.tencent.tim" to "TIM QQ",
    "com.alibaba.android.rimet" to "钉钉",
    "com.microsoft.teams" to "Teams",
    "com.ss.android.lark" to "飞书",
    "com.sankuai.meituan.dispatch.homebrew" to "美团骑手",
    "com.sankuai.meituan.dispatch.crowdsource" to "美团众包",
    "me.ele.crowdsource" to "蜂鸟众包",
    "me.ele.hbdteam" to "蜂鸟骑士",
    "com.dada.mobile.android" to "达达秒送骑士",
    "com.sfexpress.knight" to "顺丰同城骑士",
    "com.ishansong" to "闪送员",
    "com.slkj.paotui.worker" to "UU跑腿跑男端",
    "com.sfexpress.merchant" to "顺丰同城急送",
    "com.dada.mobile.shop.android" to "达达秒送",
    "com.wzmt.ipaotuirunner" to "爱跑腿骑士版",
    "com.sankuai.meituan.meituanwaimaibusiness" to "美团外卖商家版",
    "com.sankuai.meituan.merchant" to "美团开店宝",
    "me.ele.napos" to "饿了么商家版",
    "com.sdu.didi.gsui" to "滴滴车主",
    "com.huaxiaozhu.driver" to "花小猪司机端",
    "com.t3go.driver" to "T3车主",
    "cn.caocaokeji.dcdriver" to "曹操司机",
)

private val VALID_PKG_REGEX = Regex("^[A-Za-z0-9._-]+$")

private data class KeepAliveXmlData(
    val version: Int,
    val packages: List<String>,
    val hasFilterConf: Boolean = true,
    val hasVersionTag: Boolean = true,
)

private data class KeepAliveAppEntry(
    val pkg: String,
    val label: String,
    val icon: Bitmap?,
)

private data class PendingKeepAliveRemove(
    val app: KeepAliveAppEntry,
    val prohibitBackground: Boolean,
)

private data class KeepAliveScreenState(
    val hasRoot: Boolean,
    val batteryPkgEnabled: Boolean,
    val version: Int,
    val packages: List<String>,
    val installedEntries: List<KeepAliveAppEntry>,
)

internal fun enableOplusBatteryPackage(): Boolean {
    val out = runRoot(
        """
        cmd package install-existing --user 0 com.oplus.battery 2>/dev/null || pm install-existing com.oplus.battery 2>/dev/null || true
        pm enable com.oplus.battery 2>/dev/null || true
        if pm list packages -e 2>/dev/null | grep -qx "package:com.oplus.battery"; then
          echo "BAT_ENABLED=1"
        else
          echo "BAT_ENABLED=0"
        fi
        """.trimIndent(),
    ) ?: return false
    return out.contains("BAT_ENABLED=1")
}

private fun isKeepAliveConfigModified(ctx: Context): Boolean =
    ctx.settingsPrefs().getBoolean(PREF_KEEPALIVE_MODIFIED, false)

private fun setKeepAliveConfigModified(ctx: Context, modified: Boolean) {
    ctx.settingsPrefs().edit().putBoolean(PREF_KEEPALIVE_MODIFIED, modified).apply()
}

private fun renderIconBitmap(drawable: Drawable, size: Int = 96): Bitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(Canvas(bitmap))
    return bitmap
}

private fun parseKeepAliveXml(xml: String): KeepAliveXmlData {
    var version = DEFAULT_CONFIG_VERSION
    var hasFilterConf = false
    var hasVersionTag = false
    val pkgs = LinkedHashSet<String>()
    val parsedOk = runCatching {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "filter-conf" -> hasFilterConf = true
                    "version" -> {
                        val text = runCatching { parser.nextText().trim() }.getOrNull()
                        text?.toIntOrNull()?.let {
                            version = it
                            hasVersionTag = true
                        }
                    }
                    "p" -> {
                        val pkg = parser.getAttributeValue(null, "pkgName")?.trim()
                        if (!pkg.isNullOrEmpty() && VALID_PKG_REGEX.matches(pkg)) {
                            pkgs.add(pkg)
                        }
                    }
                }
            }
            event = parser.next()
        }
        true
    }.getOrDefault(false)

    if (!parsedOk) {
        if (xml.contains("<filter-conf")) hasFilterConf = true
        Regex("<version>\\s*(-?\\d+)\\s*</version>").find(xml)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            version = it
            hasVersionTag = true
        }
        Regex("""pkgName\s*=\s*["']([^"']+)["']""").findAll(xml).forEach { match ->
            val pkg = match.groupValues[1].trim()
            if (pkg.isNotEmpty() && VALID_PKG_REGEX.matches(pkg)) {
                pkgs.add(pkg)
            }
        }
    }
    return KeepAliveXmlData(
        version = version,
        packages = pkgs.toList(),
        hasFilterConf = hasFilterConf,
        hasVersionTag = hasVersionTag,
    )
}

private fun buildKeepAliveXml(version: Int, packages: List<String>): String {
    val sb = StringBuilder()
    sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    sb.append("<filter-conf>\n")
    sb.append("    <version>").append(version).append("</version>\n")
    for (pkg in packages) {
        if (!VALID_PKG_REGEX.matches(pkg)) continue
        sb.append("    <p pkgName=\"").append(pkg).append("\"/>")
        val comment = PRESET_KEEPALIVE_COMMENTS[pkg]
        if (comment != null) {
            sb.append("    <!--").append(comment).append("-->")
        }
        sb.append('\n')
    }
    sb.append("</filter-conf>\n")
    return sb.toString()
}

private fun resolveInstalledAppEntry(ctx: Context, pkg: String): KeepAliveAppEntry? {
    val pm = ctx.packageManager
    val installedInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return null
    val label = runCatching { installedInfo.loadLabel(pm).toString() }
        .getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
    val icon = runCatching { renderIconBitmap(installedInfo.loadIcon(pm)) }.getOrNull()
    return KeepAliveAppEntry(
        pkg = pkg,
        label = label,
        icon = icon,
    )
}

private fun buildSortedInstalledEntries(
    ctx: Context,
    packages: List<String>,
): List<KeepAliveAppEntry> {
    val collator = Collator.getInstance(ctx.resources.configuration.locales[0])
    return packages.distinct()
        .mapNotNull { resolveInstalledAppEntry(ctx, it) }
        .sortedWith { a, b ->
            val nameDiff = collator.compare(a.label, b.label)
            if (nameDiff != 0) nameDiff else a.pkg.compareTo(b.pkg)
        }
}

private fun readRawKeepAliveXml(): Triple<Boolean, Boolean, String?> {
    val check = runRoot(
        """
        echo "UID=$(id -u)"
        if pm list packages -e 2>/dev/null | grep -qx "package:com.oplus.battery"; then
          echo "BAT_ENABLED=1"
        else
          echo "BAT_ENABLED=0"
        fi
        if [ -s "$KEEPALIVE_PRIMARY_XML_PATH" ]; then
          echo "SRC=PRIMARY"
          cat "$KEEPALIVE_PRIMARY_XML_PATH"
        elif [ -s "$KEEPALIVE_MIRROR_XML_PATH" ]; then
          echo "SRC=MIRROR"
          cat "$KEEPALIVE_MIRROR_XML_PATH"
        else
          echo "SRC=MISSING"
        fi
        """.trimIndent(),
    ) ?: return Triple(false, false, null)

    val lines = check.lines()
    val uidLine = lines.firstOrNull { it.startsWith("UID=") }
    if (uidLine != "UID=0") return Triple(false, false, null)

    val batEnabled = lines.firstOrNull { it.startsWith("BAT_ENABLED=") } == "BAT_ENABLED=1"
    val srcIdx = lines.indexOfFirst { it.startsWith("SRC=") }
    val src = if (srcIdx >= 0) lines[srcIdx].removePrefix("SRC=").trim() else "MISSING"
    if (src == "MISSING" || srcIdx < 0 || srcIdx + 1 >= lines.size) {
        return Triple(true, batEnabled, null)
    }
    return Triple(true, batEnabled, lines.subList(srcIdx + 1, lines.size).joinToString("\n"))
}

private fun loadSystemKeepAliveState(ctx: Context): KeepAliveScreenState {
    val (hasRoot, batEnabled, xmlBody) = readRawKeepAliveXml()
    if (!hasRoot) {
        return KeepAliveScreenState(false, false, DEFAULT_CONFIG_VERSION, emptyList(), emptyList())
    }
    if (!batEnabled) {
        return KeepAliveScreenState(true, false, DEFAULT_CONFIG_VERSION, emptyList(), emptyList())
    }
    val parsed = if (!xmlBody.isNullOrBlank()) {
        parseKeepAliveXml(xmlBody)
    } else {
        KeepAliveXmlData(
            version = DEFAULT_CONFIG_VERSION,
            packages = PRESET_KEEPALIVE_COMMENTS.keys.toList(),
        )
    }
    val installedEntries = buildSortedInstalledEntries(ctx, parsed.packages)
    return KeepAliveScreenState(
        hasRoot = true,
        batteryPkgEnabled = true,
        version = parsed.version,
        packages = parsed.packages,
        installedEntries = installedEntries,
    )
}

private fun updateProtectedProhibitPref(ctx: Context, pkg: String, prohibit: Boolean) {
    val prefs = ctx.settingsPrefs()
    val existing = prefs.getStringSet(SettingsProvider.PREF_BATTERY_PROTECTED_PROHIBIT_PKGS, null)
    val updated = if (existing != null) HashSet(existing) else HashSet()
    val changed = if (prohibit) updated.add(pkg) else updated.remove(pkg)
    if (changed && prefs.edit()
            .putStringSet(SettingsProvider.PREF_BATTERY_PROTECTED_PROHIBIT_PKGS, updated)
            .commit()
    ) {
        SettingsProvider.notifySettingsChanged(ctx)
    }
}

private data class AllowProhibitLists(
    val allow: MutableList<String>,
    val prohibit: MutableList<String>,
    val intelligent: MutableList<String>,
)

private fun parseAllowProhibitLists(xml: String): AllowProhibitLists {
    val allow = mutableListOf<String>()
    val prohibit = mutableListOf<String>()
    val intelligent = mutableListOf<String>()
    runCatching {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                val tag = parser.name
                if (tag == "allow" || tag == "prohibit" || tag == "intelligent") {
                    if (parser.next() == XmlPullParser.TEXT) {
                        val text = parser.text?.trim()
                        if (!text.isNullOrEmpty()) {
                            when (tag) {
                                "allow" -> if (text !in allow) allow.add(text)
                                "prohibit" -> if (text !in prohibit) prohibit.add(text)
                                "intelligent" -> if (text !in intelligent) intelligent.add(text)
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
    }
    return AllowProhibitLists(allow, prohibit, intelligent)
}

private fun buildAllowProhibitXml(lists: AllowProhibitLists): String {
    val baos = ByteArrayOutputStream()
    val ser = Xml.newSerializer()
    ser.setOutput(baos, "UTF-8")
    ser.startDocument(null, true)
    ser.startTag(null, "gs")
    ser.startTag(null, "filter-name")
    ser.text("allow_prohibit")
    ser.endTag(null, "filter-name")
    for (p in lists.allow) {
        ser.startTag(null, "allow")
        ser.text(p)
        ser.endTag(null, "allow")
    }
    for (p in lists.prohibit) {
        ser.startTag(null, "prohibit")
        ser.text(p)
        ser.endTag(null, "prohibit")
    }
    for (p in lists.intelligent) {
        ser.startTag(null, "intelligent")
        ser.text(p)
        ser.endTag(null, "intelligent")
    }
    ser.endTag(null, "gs")
    ser.endDocument()
    ser.flush()
    return baos.toString(Charsets.UTF_8.name())
}

private fun readAllowProhibitXml(): String? {
    val out = runRoot(
        """
        if [ -s "$ALLOW_PROHIBIT_XML_PATH" ]; then
          echo "EXISTS=1"
          cat "$ALLOW_PROHIBIT_XML_PATH"
        else
          echo "EXISTS=0"
        fi
        """.trimIndent(),
    ) ?: return null
    val lines = out.lines()
    val idx = lines.indexOfFirst { it.startsWith("EXISTS=") }
    if (idx < 0 || lines[idx].trim() != "EXISTS=1" || idx + 1 >= lines.size) return null
    return lines.subList(idx + 1, lines.size).joinToString("\n")
}

private fun writeAllowProhibitXml(lists: AllowProhibitLists): Boolean {
    val xml = buildAllowProhibitXml(lists)
    val b64 = Base64.encodeToString(xml.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    val out = runRoot(
        """
        set -e
        target="$ALLOW_PROHIBIT_XML_PATH"
        dir=$(dirname "${'$'}target")
        if [ ! -d "${'$'}dir" ]; then
          mkdir -p "${'$'}dir"
          chown system:system "${'$'}dir" 2>/dev/null || true
          chmod 0755 "${'$'}dir" 2>/dev/null || true
        fi
        tmp="${'$'}target.tmp.${'$'}${'$'}"
        echo '$b64' | base64 -d > "${'$'}tmp"
        if [ ! -s "${'$'}tmp" ]; then
          rm -f "${'$'}tmp"
          exit 1
        fi
        if [ -f "${'$'}target" ]; then
          chown --reference="${'$'}target" "${'$'}tmp" 2>/dev/null || chown system:system "${'$'}tmp" 2>/dev/null || true
          chmod --reference="${'$'}target" "${'$'}tmp" 2>/dev/null || chmod 0644 "${'$'}tmp" 2>/dev/null || true
          chcon --reference="${'$'}target" "${'$'}tmp" 2>/dev/null || true
        else
          chown system:system "${'$'}tmp" 2>/dev/null || true
          chmod 0644 "${'$'}tmp" 2>/dev/null || true
        fi
        mv -f "${'$'}tmp" "${'$'}target"
        command -v restorecon >/dev/null 2>&1 && restorecon "${'$'}target" 2>/dev/null || true
        echo "WRITE_OK"
        """.trimIndent(),
    ) ?: return false
    return out.contains("WRITE_OK")
}

private fun prohibitAppBackground(ctx: Context, pkg: String) {
    if (!VALID_PKG_REGEX.matches(pkg)) return
    val rawXml = readAllowProhibitXml()
    val lists = if (!rawXml.isNullOrBlank()) {
        parseAllowProhibitLists(rawXml)
    } else {
        AllowProhibitLists(mutableListOf(), mutableListOf(), mutableListOf())
    }
    lists.allow.remove(pkg)
    lists.intelligent.remove(pkg)
    if (pkg !in lists.prohibit) {
        lists.prohibit.add(pkg)
    }
    writeAllowProhibitXml(lists)
    runRoot(
        """
        cmd appops set "$pkg" RUN_IN_BACKGROUND ignore 2>/dev/null || true
        cmd appops set "$pkg" RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true
        dumpsys deviceidle whitelist "-$pkg" >/dev/null 2>&1 || true
        if [ -f "$BPM_WHITELIST_XML_PATH" ] && grep -Fq 'att="$pkg"' "$BPM_WHITELIST_XML_PATH"; then
          tmp="$BPM_WHITELIST_XML_PATH.cm_tmp"
          grep -Fv 'att="$pkg"' "$BPM_WHITELIST_XML_PATH" > "${'$'}tmp" 2>/dev/null && {
            chown --reference="$BPM_WHITELIST_XML_PATH" "${'$'}tmp" 2>/dev/null || chown system:system "${'$'}tmp" 2>/dev/null || true
            chmod --reference="$BPM_WHITELIST_XML_PATH" "${'$'}tmp" 2>/dev/null || chmod 0644 "${'$'}tmp" 2>/dev/null || true
            chcon --reference="$BPM_WHITELIST_XML_PATH" "${'$'}tmp" 2>/dev/null || true
            mv -f "${'$'}tmp" "$BPM_WHITELIST_XML_PATH"
            command -v restorecon >/dev/null 2>&1 && restorecon "$BPM_WHITELIST_XML_PATH" 2>/dev/null || true
          } || rm -f "${'$'}tmp"
        fi
        if [ -f "$BLACK_HANS_DYNAMIC_XML_PATH" ] && ! grep -Fq 'att="$pkg"' "$BLACK_HANS_DYNAMIC_XML_PATH"; then
          tmp="$BLACK_HANS_DYNAMIC_XML_PATH.cm_tmp"
          awk -v pkg="$pkg" '
            { lines[NR] = ${'$'}0; if (${'$'}0 ~ /<\/[A-Za-z0-9_-]+>[[:space:]]*$/) last_close = NR }
            END {
              for (i = 1; i <= NR; i++) {
                if (i == last_close) {
                  print "    <p att=\"" pkg "\" />"
                }
                print lines[i]
              }
            }
          ' "$BLACK_HANS_DYNAMIC_XML_PATH" > "${'$'}tmp" 2>/dev/null && [ -s "${'$'}tmp" ] && {
            chown --reference="$BLACK_HANS_DYNAMIC_XML_PATH" "${'$'}tmp" 2>/dev/null || chown system:system "${'$'}tmp" 2>/dev/null || true
            chmod --reference="$BLACK_HANS_DYNAMIC_XML_PATH" "${'$'}tmp" 2>/dev/null || chmod 0644 "${'$'}tmp" 2>/dev/null || true
            chcon --reference="$BLACK_HANS_DYNAMIC_XML_PATH" "${'$'}tmp" 2>/dev/null || true
            mv -f "${'$'}tmp" "$BLACK_HANS_DYNAMIC_XML_PATH"
            command -v restorecon >/dev/null 2>&1 && restorecon "$BLACK_HANS_DYNAMIC_XML_PATH" 2>/dev/null || true
          } || rm -f "${'$'}tmp"
        fi
        """.trimIndent(),
    )
    updateProtectedProhibitPref(ctx, pkg, prohibit = true)
}

private fun restoreAppToIntelligentIfProhibited(ctx: Context, pkg: String) {
    if (!VALID_PKG_REGEX.matches(pkg)) return
    val rawXml = readAllowProhibitXml()
    val lists = if (!rawXml.isNullOrBlank()) parseAllowProhibitLists(rawXml) else null
    val inProhibitXml = lists != null && pkg in lists.prohibit
    val inProtectedPref = ctx.settingsPrefs()
        .getStringSet(SettingsProvider.PREF_BATTERY_PROTECTED_PROHIBIT_PKGS, emptySet())
        .orEmpty()
        .contains(pkg)
    val appOpsState = runRoot(
        """
        cmd appops get "$pkg" RUN_IN_BACKGROUND 2>/dev/null
        cmd appops get "$pkg" RUN_ANY_IN_BACKGROUND 2>/dev/null
        """.trimIndent(),
    ).orEmpty()
    val isAppOpsProhibited = appOpsState.contains("ignore") || appOpsState.contains("deny")
    if (!inProhibitXml && !inProtectedPref && !isAppOpsProhibited) {
        return
    }
    if (inProhibitXml && lists != null) {
        lists.prohibit.remove(pkg)
        writeAllowProhibitXml(lists)
    }
    runRoot(
        """
        cmd appops set "$pkg" RUN_IN_BACKGROUND allow 2>/dev/null || true
        cmd appops set "$pkg" RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
        if [ -f "$BLACK_HANS_DYNAMIC_XML_PATH" ] && grep -Fq 'att="$pkg"' "$BLACK_HANS_DYNAMIC_XML_PATH"; then
          tmp="$BLACK_HANS_DYNAMIC_XML_PATH.cm_tmp"
          grep -Fv 'att="$pkg"' "$BLACK_HANS_DYNAMIC_XML_PATH" > "${'$'}tmp" 2>/dev/null && {
            chown --reference="$BLACK_HANS_DYNAMIC_XML_PATH" "${'$'}tmp" 2>/dev/null || chown system:system "${'$'}tmp" 2>/dev/null || true
            chmod --reference="$BLACK_HANS_DYNAMIC_XML_PATH" "${'$'}tmp" 2>/dev/null || chmod 0644 "${'$'}tmp" 2>/dev/null || true
            chcon --reference="$BLACK_HANS_DYNAMIC_XML_PATH" "${'$'}tmp" 2>/dev/null || true
            mv -f "${'$'}tmp" "$BLACK_HANS_DYNAMIC_XML_PATH"
            command -v restorecon >/dev/null 2>&1 && restorecon "$BLACK_HANS_DYNAMIC_XML_PATH" 2>/dev/null || true
          } || rm -f "${'$'}tmp"
        fi
        """.trimIndent(),
    )
    if (inProtectedPref) {
        updateProtectedProhibitPref(ctx, pkg, prohibit = false)
    }
}

private fun writeSystemKeepAliveConfig(packages: List<String>, version: Int): Boolean {
    val xml = buildKeepAliveXml(version, packages)
    val b64 = Base64.encodeToString(xml.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    val script = """
        set -e
        write_one() {
          target="${'$'}1"
          dir=$(dirname "${'$'}target")
          if [ ! -d "${'$'}dir" ]; then
            mkdir -p "${'$'}dir"
            chown system:system "${'$'}dir" 2>/dev/null || true
            chmod 0755 "${'$'}dir" 2>/dev/null || true
          fi
          tmp="${'$'}target.tmp.${'$'}${'$'}"
          echo '$b64' | base64 -d > "${'$'}tmp"
          if [ ! -s "${'$'}tmp" ]; then
            rm -f "${'$'}tmp"
            return 1
          fi
          if [ -f "${'$'}target" ]; then
            chown --reference="${'$'}target" "${'$'}tmp" 2>/dev/null || chown system:system "${'$'}tmp" 2>/dev/null || true
            chmod --reference="${'$'}target" "${'$'}tmp" 2>/dev/null || chmod 0644 "${'$'}tmp" 2>/dev/null || true
            chcon --reference="${'$'}target" "${'$'}tmp" 2>/dev/null || true
          else
            chown system:system "${'$'}tmp" 2>/dev/null || true
            chmod 0644 "${'$'}tmp" 2>/dev/null || true
          fi
          mv -f "${'$'}tmp" "${'$'}target"
          command -v restorecon >/dev/null 2>&1 && restorecon "${'$'}target" 2>/dev/null || true
          [ -s "${'$'}target" ]
        }
        write_one "$KEEPALIVE_PRIMARY_XML_PATH"
        write_one "$KEEPALIVE_MIRROR_XML_PATH"
        echo "WRITE_OK"
    """.trimIndent()
    val out = runRoot(script) ?: return false
    return out.contains("WRITE_OK")
}

private fun pollOfficialConfigUpdated(timeoutMs: Long, intervalMs: Long): KeepAliveXmlData? {
    val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
    while (true) {
        val (hasRoot, _, xmlBody) = readRawKeepAliveXml()
        if (hasRoot && !xmlBody.isNullOrBlank()) {
            val parsed = parseKeepAliveXml(xmlBody)
            if (parsed.hasVersionTag && parsed.version > 0) {
                return parsed
            }
        }
        if (android.os.SystemClock.elapsedRealtime() >= deadline) return null
        try {
            Thread.sleep(intervalMs)
        } catch (_: InterruptedException) {
            return null
        }
    }
}

/**
 * Downgrades the local XML version to -1 so Battery.apk's ConfigUpdateUtil#V0() unconditionally
 * refreshes it (from RUS if present, otherwise falling back to assets/sys_hide_prohibit_app_list.xml
 * when localVersion == -1), then triggers the native update broadcast and falls back to restarting
 * OplusBatteryService so OplusBatteryApp$b runs g10.P() -> g10.V0().
 * Restores the previous config if the native refresh does not complete.
 */
private fun restoreOfficialKeepAliveConfig(
    previousPackages: List<String>,
    previousVersion: Int,
): KeepAliveXmlData? {
    if (!writeSystemKeepAliveConfig(previousPackages, DOWNGRADE_TRIGGER_VERSION)) {
        return null
    }
    runRoot(
        "am broadcast -a oplus.intent.action.ROM_UPDATE_CONFIG_SUCCESS " +
            "-p com.oplus.battery --esal ROM_UPDATE_CONFIG_LIST sys_hide_prohibit_app_list " +
            ">/dev/null 2>&1 || true",
    )
    pollOfficialConfigUpdated(timeoutMs = 2000L, intervalMs = 200L)?.let { return it }

    runRoot(
        "am force-stop com.oplus.battery 2>/dev/null || true; " +
            "sleep 0.3; " +
            "am start-service -n com.oplus.battery/com.oplus.battery.OplusBatteryService " +
            ">/dev/null 2>&1 || true",
    )
    pollOfficialConfigUpdated(timeoutMs = 4000L, intervalMs = 250L)?.let { return it }

    writeSystemKeepAliveConfig(previousPackages, previousVersion)
    return null
}

private fun loadSelectableInstalledApps(ctx: Context): List<KeepAliveAppEntry> {
    val output = runRoot("cmd package list packages -3 --user current") ?: return emptyList()
    val pm = ctx.packageManager
    val collator = Collator.getInstance(ctx.resources.configuration.locales[0])
    return output.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("package:") }
        .map { it.removePrefix("package:").trim() }
        .filter { it.isNotEmpty() && VALID_PKG_REGEX.matches(it) }
        .distinct()
        .mapNotNull { pkg ->
            val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return@mapNotNull null
            val label = runCatching { info.loadLabel(pm).toString() }
                .getOrNull()?.takeIf { s -> s.isNotBlank() } ?: pkg
            val icon = runCatching { renderIconBitmap(info.loadIcon(pm)) }.getOrNull()
            KeepAliveAppEntry(
                pkg = pkg,
                label = label,
                icon = icon,
            )
        }
        .sortedWith { a, b ->
            val diff = collator.compare(a.label, b.label)
            if (diff != 0) diff else a.pkg.compareTo(b.pkg)
        }
        .toList()
}

@Composable
internal fun SystemKeepAliveAppsScreen(
    ctx: Context,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val mainListState = rememberLazyListState()
    val pickerListState = rememberLazyListState()
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<KeepAliveScreenState?>(null) }
    var modified by remember { mutableStateOf(isKeepAliveConfigModified(ctx)) }
    var choices by remember { mutableStateOf<List<KeepAliveAppEntry>?>(null) }
    var pendingRemove by remember { mutableStateOf<PendingKeepAliveRemove?>(null) }
    var confirmRestoreOfficial by remember { mutableStateOf(false) }
    var promptEnableBattery by remember { mutableStateOf(false) }

    val activeListState = if (picking) pickerListState else mainListState
    val listScroll = rememberSettingsListScroll(activeListState)

    BackHandler(enabled = picking || busy) {
        if (!busy) picking = false
    }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { loadSystemKeepAliveState(ctx) }
        state = loaded
        if (loaded.hasRoot && !loaded.batteryPkgEnabled) {
            promptEnableBattery = true
        }
    }

    LaunchedEffect(picking) {
        if (picking) {
            choices = null
            pickerListState.scrollToItem(0)
            choices = withContext(Dispatchers.IO) {
                loadSelectableInstalledApps(ctx)
            }
        }
    }

    fun applyPackageMutation(
        targetPackages: List<String>,
        targetVersion: Int,
        successToastRes: Int,
        exitPicking: Boolean = false,
        afterWriteIo: (() -> Unit)? = null,
    ) {
        if (busy) return
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val written = writeSystemKeepAliveConfig(targetPackages, targetVersion)
                if (written) {
                    afterWriteIo?.invoke()
                }
                written
            }
            if (ok) {
                setKeepAliveConfigModified(ctx, true)
                modified = true
                val rebuilt = withContext(Dispatchers.IO) {
                    buildSortedInstalledEntries(ctx, targetPackages)
                }
                state = KeepAliveScreenState(
                    hasRoot = true,
                    batteryPkgEnabled = true,
                    version = targetVersion,
                    packages = targetPackages,
                    installedEntries = rebuilt,
                )
                if (exitPicking) {
                    picking = false
                    mainListState.scrollToItem(0)
                }
                Toast.makeText(ctx, ctx.getString(successToastRes), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(ctx, ctx.getString(R.string.ui_save_failed), Toast.LENGTH_SHORT).show()
            }
            busy = false
        }
    }

    val backupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/xml"),
    ) { uri ->
        val current = state ?: return@rememberLauncherForActivityResult
        if (uri == null || busy) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val xml = buildKeepAliveXml(current.version, current.packages)
                    val out = checkNotNull(ctx.contentResolver.openOutputStream(uri, "wt"))
                    out.use { it.write(xml.toByteArray(Charsets.UTF_8)) }
                }
                Toast.makeText(ctx, ctx.getString(R.string.ui_keepalive_backup_success), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(ctx, ctx.getString(R.string.ui_keepalive_backup_failed), Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }

    val restoreFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null || busy) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val parsed = withContext(Dispatchers.IO) {
                    val input = checkNotNull(ctx.contentResolver.openInputStream(uri))
                    val text = input.use { stream ->
                        val buffer = ByteArray(8192)
                        val out = ByteArrayOutputStream()
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            require(out.size() + n <= KEEPALIVE_BACKUP_MAX_BYTES) { "File too large" }
                            out.write(buffer, 0, n)
                        }
                        out.toString(Charsets.UTF_8.name())
                    }
                    val data = parseKeepAliveXml(text)
                    require(data.hasFilterConf && (data.hasVersionTag || data.packages.isNotEmpty())) {
                        "Invalid keepalive XML"
                    }
                    data
                }
                val ok = withContext(Dispatchers.IO) {
                    writeSystemKeepAliveConfig(parsed.packages, parsed.version)
                }
                if (ok) {
                    setKeepAliveConfigModified(ctx, true)
                    modified = true
                    val rebuilt = withContext(Dispatchers.IO) {
                        buildSortedInstalledEntries(ctx, parsed.packages)
                    }
                    state = KeepAliveScreenState(
                        hasRoot = true,
                        batteryPkgEnabled = true,
                        version = parsed.version,
                        packages = parsed.packages,
                        installedEntries = rebuilt,
                    )
                    Toast.makeText(ctx, ctx.getString(R.string.ui_keepalive_restore_file_success), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(ctx, ctx.getString(R.string.ui_keepalive_restore_file_failed), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(ctx, ctx.getString(R.string.ui_keepalive_restore_file_failed), Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }

    Scaffold(
        topBar = {
            SettingsTopAppBar(
                title = ctx.getString(
                    if (picking) R.string.ui_select_apps else R.string.ui_system_keepalive_apps_title,
                ),
                scrollBehavior = listScroll.appBar,
                navigationIcon = {
                    IconButton(onClick = { if (!busy) { if (picking) picking = false else onBack() } }) {
                        Icon(
                            imageVector = COUIIcons.Back,
                            contentDescription = ctx.getString(R.string.ui_back),
                            tint = COUITheme.colorScheme.onSurface,
                            modifier = Modifier.size(SETTINGS_BACK_ICON),
                        )
                    }
                },
                actions = {
                    if (!picking) {
                        if (state?.hasRoot == true && state?.batteryPkgEnabled == true && !busy) {
                            BasicText(
                                text = ctx.getString(R.string.ui_add),
                                style = COUITheme.textStyles.body1.copy(color = COUITheme.colorScheme.primary),
                                modifier = Modifier
                                    .clickable { picking = true }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                        RestartMenu(ctx)
                    }
                },
            )
        },
    ) { padding ->
        SettingsLazyColumn(
            scroll = listScroll,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            item { Spacer(Modifier.height(12.dp)) }
            if (picking) {
                item {
                    SettingsSmallTitle(ctx.getString(R.string.ui_non_system_apps))
                }
                val existingSet = state?.packages.orEmpty().toSet()
                val available = choices?.filter { it.pkg !in existingSet }
                when {
                    available == null -> item { SettingsSmallTitle(ctx.getString(R.string.ui_loading)) }
                    available.isEmpty() -> item { SettingsSmallTitle(ctx.getString(R.string.ui_no_apps)) }
                    else -> itemsIndexed(available, key = { _, app -> app.pkg }) { index, app ->
                        SettingsCardRow(first = index == 0, last = index == available.lastIndex) {
                            if (index > 0) SettingsItemDivider()
                            KeepAliveAppRow(
                                app = app,
                                enabled = !busy,
                                onClick = {
                                    val current = state ?: return@KeepAliveAppRow
                                    if (app.pkg in current.packages) return@KeepAliveAppRow
                                    val nextPackages = current.packages + app.pkg
                                    applyPackageMutation(
                                        targetPackages = nextPackages,
                                        targetVersion = current.version,
                                        successToastRes = R.string.ui_keepalive_added,
                                        exitPicking = true,
                                        afterWriteIo = {
                                            restoreAppToIntelligentIfProhibited(ctx, app.pkg)
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            } else {
                val current = state
                when {
                    current == null -> item { SettingsSmallTitle(ctx.getString(R.string.ui_loading)) }
                    !current.hasRoot -> item { SettingsSmallTitle(ctx.getString(R.string.ui_root_denied)) }
                    !current.batteryPkgEnabled -> Unit
                    else -> {
                        item(key = "keepalive_actions_card") {
                            SettingsCard {
                                ArrowPreference(
                                    title = ctx.getString(R.string.ui_keepalive_backup),
                                    enabled = !busy,
                                    onClick = {
                                        if (!busy) backupLauncher.launch(KEEPALIVE_BACKUP_FILENAME)
                                    },
                                )
                                SettingsItemDivider()
                                ArrowPreference(
                                    title = ctx.getString(R.string.ui_keepalive_restore_file),
                                    enabled = !busy,
                                    onClick = {
                                        if (!busy) {
                                            restoreFileLauncher.launch(
                                                arrayOf(
                                                    "text/xml",
                                                    "application/xml",
                                                    "text/plain",
                                                    "application/octet-stream",
                                                ),
                                            )
                                        }
                                    },
                                )
                                SettingsItemDivider()
                                ArrowPreference(
                                    title = ctx.getString(R.string.ui_keepalive_restore_official),
                                    enabled = !busy && modified,
                                    onClick = {
                                        if (!busy && modified) confirmRestoreOfficial = true
                                    },
                                )
                            }
                        }

                        if (current.installedEntries.isNotEmpty()) {
                            item(key = "keepalive_apps_header") {
                                SettingsSmallTitle(ctx.getString(R.string.ui_keepalive_actions_subtitle))
                            }
                            itemsIndexed(
                                items = current.installedEntries,
                                key = { _, app -> app.pkg },
                            ) { index, app ->
                                SettingsCardRow(
                                    first = index == 0,
                                    last = index == current.installedEntries.lastIndex,
                                ) {
                                    if (index > 0) SettingsItemDivider()
                                    KeepAliveActionRow(
                                        app = app,
                                        enabled = !busy,
                                        onSelectRemove = { prohibitBg ->
                                            pendingRemove = PendingKeepAliveRemove(app, prohibitBg)
                                        },
                                    )
                                }
                            }
                        } else {
                            item(key = "keepalive_apps_header") {
                                SettingsSmallTitle(ctx.getString(R.string.ui_keepalive_actions_subtitle))
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(20.dp)) }
        }
    }

    pendingRemove?.let { target ->
        SettingsConfirmDialog(
            title = ctx.getString(R.string.ui_keepalive_remove_warning_title),
            text = disabledAppsWarningText(R.string.ui_keepalive_remove_warning_body),
            confirmLabel = ctx.getString(R.string.ui_disabled_apps_continue),
            dismissLabel = ctx.getString(R.string.ui_cancel),
            onDismiss = { pendingRemove = null },
            onConfirm = {
                pendingRemove = null
                val current = state ?: return@SettingsConfirmDialog
                val nextPackages = current.packages.filterNot { it == target.app.pkg }
                applyPackageMutation(
                    targetPackages = nextPackages,
                    targetVersion = current.version,
                    successToastRes = if (target.prohibitBackground) {
                        R.string.ui_keepalive_removed_and_prohibited
                    } else {
                        R.string.ui_keepalive_removed
                    },
                    afterWriteIo = if (target.prohibitBackground) {
                        { prohibitAppBackground(ctx, target.app.pkg) }
                    } else {
                        null
                    },
                )
            },
        )
    }

    if (confirmRestoreOfficial) {
        SettingsConfirmDialog(
            title = ctx.getString(R.string.ui_keepalive_restore_official),
            text = AnnotatedString(ctx.getString(R.string.ui_keepalive_restore_official_confirm)),
            confirmLabel = ctx.getString(R.string.ui_confirm),
            dismissLabel = ctx.getString(R.string.ui_cancel),
            onDismiss = { confirmRestoreOfficial = false },
            onConfirm = {
                confirmRestoreOfficial = false
                val current = state ?: return@SettingsConfirmDialog
                if (busy || !modified) return@SettingsConfirmDialog
                busy = true
                scope.launch {
                    val restored = withContext(Dispatchers.IO) {
                        restoreOfficialKeepAliveConfig(current.packages, current.version)
                    }
                    if (restored != null) {
                        setKeepAliveConfigModified(ctx, false)
                        modified = false
                        val rebuilt = withContext(Dispatchers.IO) {
                            buildSortedInstalledEntries(ctx, restored.packages)
                        }
                        state = KeepAliveScreenState(
                            hasRoot = true,
                            batteryPkgEnabled = true,
                            version = restored.version,
                            packages = restored.packages,
                            installedEntries = rebuilt,
                        )
                        Toast.makeText(
                            ctx,
                            ctx.getString(R.string.ui_keepalive_restore_official_success),
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        Toast.makeText(
                            ctx,
                            ctx.getString(R.string.ui_keepalive_restore_official_failed),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    busy = false
                }
            },
        )
    }

    if (promptEnableBattery) {
        SettingsConfirmDialog(
            title = ctx.getString(R.string.ui_keepalive_enable_battery_title),
            text = AnnotatedString(ctx.getString(R.string.ui_keepalive_enable_battery_body)),
            confirmLabel = ctx.getString(R.string.ui_keepalive_enable_battery_confirm),
            dismissLabel = ctx.getString(R.string.ui_cancel),
            onDismiss = {
                promptEnableBattery = false
                onBack()
            },
            onConfirm = {
                promptEnableBattery = false
                if (busy) return@SettingsConfirmDialog
                busy = true
                scope.launch {
                    val enabled = withContext(Dispatchers.IO) { enableOplusBatteryPackage() }
                    if (enabled) {
                        state = withContext(Dispatchers.IO) { loadSystemKeepAliveState(ctx) }
                        Toast.makeText(
                            ctx,
                            ctx.getString(R.string.ui_keepalive_enable_battery_success),
                            Toast.LENGTH_SHORT,
                        ).show()
                        busy = false
                    } else {
                        Toast.makeText(
                            ctx,
                            ctx.getString(R.string.ui_keepalive_enable_battery_failed),
                            Toast.LENGTH_LONG,
                        ).show()
                        busy = false
                        onBack()
                    }
                }
            },
        )
    }
}

@Composable
private fun KeepAliveActionRow(
    app: KeepAliveAppEntry,
    enabled: Boolean,
    onSelectRemove: (prohibitBackground: Boolean) -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        KeepAliveAppRow(
            app = app,
            enabled = enabled,
            onClick = { if (enabled) expanded = true },
        )
        SettingsRowActionMenu(
            expanded = expanded && enabled,
            onDismiss = { expanded = false },
            items = listOf(
                ActionMenuItem(ctx.getString(R.string.ui_keepalive_action_remove)) {
                    onSelectRemove(false)
                },
                ActionMenuItem(ctx.getString(R.string.ui_keepalive_action_remove_and_prohibit)) {
                    onSelectRemove(true)
                },
            ),
        )
    }
}

@Composable
private fun KeepAliveAppRow(
    app: KeepAliveAppEntry,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        app.icon?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp)),
            )
        } ?: Box(
            modifier = Modifier
                .size(32.dp)
                .background(COUITheme.colorScheme.onSurfaceVariantSummary, RoundedCornerShape(8.dp)),
        )
        Column(
            modifier = Modifier
                .padding(start = 12.dp)
                .weight(1f),
        ) {
            BasicText(
                text = app.label,
                style = COUITheme.textStyles.body1.copy(color = COUITheme.colorScheme.onSurface),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (app.label != app.pkg) {
                BasicText(
                    text = app.pkg,
                    style = COUITheme.textStyles.body2.copy(
                        color = COUITheme.colorScheme.onSurfaceVariantSummary,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
