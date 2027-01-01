package com.rikumi.colorosmod

import android.content.Context
import android.widget.Toast
import java.io.File
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val PRIVACY_PROTECT_PAGE = "privacy_protection"

private const val PREF_DISABLED_CARRIER_PKGS = "privacy_disabled_carrier_pkgs"
private const val PREF_DISABLED_VENDOR_PKGS = "privacy_disabled_vendor_pkgs"
private const val PREF_GLOBAL_CLIPBOARD_BLOCKED_PKGS = "privacy_global_clipboard_blocked_pkgs"

private const val PREF_PERSIST_SYS_TELEM = "privacy_opt_persist_sys_telem"
private const val PREF_PERSIST_BG_LOC = "privacy_opt_persist_bg_loc"
private const val PREF_PERSIST_VENDOR_BG = "privacy_opt_persist_vendor_bg"
private const val PREF_PERSIST_COMMERCIAL_APPLIST = "privacy_opt_persist_commercial_applist"
private const val PREF_PERSIST_COMMERCIAL_LAN = "privacy_opt_persist_commercial_lan"
private const val PREF_PERSIST_MOTION_SENSOR = "privacy_opt_persist_motion_sensor"

private const val PRIVACY_HOSTS_MODULE_ID = "colorosmod_privacy_hosts"
private const val PRIVACY_HOSTS_MODDIR = "/data/adb/modules/$PRIVACY_HOSTS_MODULE_ID"
private const val PRIVACY_HOSTS_FALLBACK_DIR = "/data/adb/$PRIVACY_HOSTS_MODULE_ID"
private const val PRIVACY_HOSTS_LEGACY_MODDIR = "/data/adb/modules/coloros_privacy_hosts"
private const val PRIVACY_HOSTS_LEGACY_FALLBACK_DIR = "/data/adb/coloros_privacy_hosts"

private val PRIVACY_HOSTS_ASSET_FILES = listOf(
    "module.prop",
    "common.sh",
    "action.sh",
    "service.sh",
    "post-fs-data.sh",
    "late-load.sh",
    "uninstall.sh",
    "hosts.rules",
)

// 三大运营商（中国移动 / 中国联通 / 中国电信）自注册与 DMYK 遥测包统一清单。
private val CARRIER_TELEMETRY_PACKAGES = listOf(
    "com.mobiletools.systemhelper",
    "com.coloros.regservice",
    "com.daemon.shelper",
    "com.cmcc.dm",
    "com.chinamobile.dm",
    "com.oppo.ctautoregist",
    "com.oplus.ctautoregist",
    "com.ct.dm",
    "com.coloros.activation",
    "com.cucc.dm",
    "com.dmyk.android.telephony",
    "cn.richinfo.dm",
    "com.cota.notification",
)

// 厂商统计、日志采集、策略上报与静默组件更新包（不含安全中心与穿戴健康）。
private val VENDOR_TELEMETRY_PACKAGES = listOf(
    "com.oplus.statistics.rom",
    "com.oplus.onetrace",
    "com.oplus.obrain",
    "com.oplus.deepthinker",
    "com.oplus.cosa",
    "com.oplus.sau",
    "com.oplus.sauhelper",
    "com.oplus.cota",
    "com.oplus.romupdate",
)

// 无法整包卸载或按 UID 断网的内置厂商服务，通过 AppOps 统一压制后台运行。
private val VENDOR_BG_SUPPRESS_PACKAGES = listOf(
    "com.oplus.sau",
    "com.oplus.sauhelper",
    "com.oplus.trafficmonitor",
    "com.oplus.healthservice",
    "com.heytap.market",
    "com.oplus.location",
)

// 常见高风险商业应用清单（避开地图导航及米家/绿米等需局域网通信的智能家居应用）。
private val COMMERCIAL_PRIVACY_PACKAGES = listOf(
    "com.tencent.mm",
    "com.tencent.mobileqq",
    "com.tencent.wework",
    "com.taobao.taobao",
    "com.taobao.idlefish",
    "com.eg.android.AlipayGphone",
    "com.netease.cloudmusic",
    "com.xingin.xhs",
    "com.ss.android.ugc.aweme",
    "com.jingdong.app.mall",
    "com.xunmeng.pinduoduo",
    "com.sankuai.meituan",
)

private const val UTRACE_DISABLED_JSON =
    """{"log_enabled":false,"log_enabled_v2":false,"log_expire_days":1,"log_expire_days_v2":1,"max_log_files_mb":1,"max_log_file_size_mb":1,"HLOG_CONFIG_ENV":0}"""

private const val FIND_BLE_DISABLED_JSON =
    """{"finderMaxTimesPerDay":0,"notifyFindMaxTimesPerDay":0,"reportLocationFrequencyMs":86400000,"switchStatus":0}"""

private enum class PrivacyQuickFix {
    NONE,
    DISABLE_CARRIER_TELEMETRY,
    DISABLE_VENDOR_TELEMETRY,
    SUPPRESS_VENDOR_BG,
    DISABLE_SYSTEM_TELEMETRY_SETTINGS,
    ENABLE_PRIVACY_HOSTS,
    BLOCK_COMMERCIAL_APP_LIST,
    BLOCK_COMMERCIAL_LAN,
    RESTRICT_MOTION_SENSORS,
}

private data class PrivacyScanItem(
    val id: String,
    val title: String,
    val summary: String? = null,
    val severity: BatteryScanSeverity,
    val quickFix: PrivacyQuickFix = PrivacyQuickFix.NONE,
)

private data class PrivacySnapshot(
    val hasRoot: Boolean = false,
    val carrierInstalledCount: Int = 0,
    val carrierActiveCount: Int = 0,
    val vendorActiveCount: Int = 0,
    val vendorBgAllowedCount: Int = 0,
    val vendorBgInstalledCount: Int = 0,
    val telemetrySettingsOpenCount: Int = 0,
    val privacyHostsModuleInstalled: Boolean = false,
    val privacyHostsActive: Boolean = false,
    val privateDnsHostname: Boolean = false,
    val bgLocationTightened: Boolean = false,
    val commercialAppListOpenCount: Int = 0,
    val commercialLanOpenCount: Int = 0,
    val commercialInstalledCount: Int = 0,
    val motionSensorInstalledCount: Int = 0,
    val motionSensorAllowedCount: Int = 0,
    val globalClipboardBlocked: Boolean = false,
)

internal val PrivacyProtectCategoryIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "PrivacyProtectCategoryIcon",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 3f)
            lineTo(19f, 5.8f)
            verticalLineTo(11.4f)
            curveTo(19f, 16.0f, 16.0f, 19.4f, 12f, 21f)
            curveTo(8.0f, 19.4f, 5f, 16.0f, 5f, 11.4f)
            verticalLineTo(5.8f)
            close()
        }
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(9.2f, 12.1f)
            lineTo(11.1f, 14.0f)
            lineTo(15.0f, 10.1f)
        }
    }.build()
}

private fun scanPrivacySnapshot(ctx: Context): PrivacySnapshot {
    ensurePersistedOptimizationsForCurrentSystemServer(ctx)
    val carrierList = CARRIER_TELEMETRY_PACKAGES.joinToString(" ")
    val vendorList = VENDOR_TELEMETRY_PACKAGES.joinToString(" ")
    val vendorBgList = VENDOR_BG_SUPPRESS_PACKAGES.joinToString(" ")
    val commercialList = COMMERCIAL_PRIVACY_PACKAGES.joinToString(" ")
    val motionPkgs = commercialList
    val script = """
        echo "UID=$(id -u)"
        enabled_pkgs=$(pm list packages -e --user 0 2>/dev/null)
        all_pkgs=$(pm list packages -u 2>/dev/null)
        c_inst=0; c_act=0
        for p in $carrierList; do
          echo "${'$'}all_pkgs" | grep -qx "package:${'$'}p" && c_inst=$((c_inst + 1))
          echo "${'$'}enabled_pkgs" | grep -qx "package:${'$'}p" && c_act=$((c_act + 1))
        done
        echo "CARRIER_INST=${'$'}c_inst"
        echo "CARRIER_ACT=${'$'}c_act"

        v_act=0
        for p in $vendorList; do
          echo "${'$'}enabled_pkgs" | grep -qx "package:${'$'}p" && v_act=$((v_act + 1))
        done
        echo "VENDOR_ACT=${'$'}v_act"

        vbg_inst=0; vbg_allow=0
        for p in $vendorBgList; do
          if echo "${'$'}enabled_pkgs" | grep -qx "package:${'$'}p"; then
            vbg_inst=$((vbg_inst + 1))
            op=$(cmd appops get "${'$'}p" RUN_ANY_IN_BACKGROUND 2>/dev/null | tr '\n' ' ')
            echo "${'$'}op" | grep -qE 'ignore|deny' || vbg_allow=$((vbg_allow + 1))
          fi
        done
        echo "VBG_INST=${'$'}vbg_inst"
        echo "VBG_ALLOW=${'$'}vbg_allow"

        t_open=0
        [ "$(settings get global upload_apk_enable 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get global oplus_customize_system_stable_plan_switch 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get global send_action_app_error 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        pv=$(settings get global package_verifier_user_consent 2>/dev/null)
        [ "${'$'}pv" != "-1" ] && [ "${'$'}pv" != "0" ] && [ "${'$'}pv" != "null" ] && [ -n "${'$'}pv" ] && t_open=$((t_open + 1))
        [ "$(settings get global activity_starts_logging_enabled 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get system oplus_customize_cta_user_experience 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get system oplus_customize_cta_auto_update_virus 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get secure system_safe_guard 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        echo "TELEM_OPEN=${'$'}t_open"

        hosts_mod=0
        hosts_ok=0
        hosts_dir=""
        for d in "$PRIVACY_HOSTS_MODDIR" "$PRIVACY_HOSTS_FALLBACK_DIR" "$PRIVACY_HOSTS_LEGACY_MODDIR" "$PRIVACY_HOSTS_LEGACY_FALLBACK_DIR"; do
          if [ -d "${'$'}d" ]; then
            hosts_dir="${'$'}d"
            break
          fi
        done
        if [ -n "${'$'}hosts_dir" ]; then
          hosts_mod=1
          if [ ! -f "${'$'}hosts_dir/disable" ] && grep -qE 'colorosmod_privacy_hosts|coloros_privacy_hosts|oppomobile\.com' /etc/hosts 2>/dev/null; then
            hosts_ok=1
          fi
        elif grep -qE 'colorosmod_privacy_hosts|coloros_privacy_hosts|oppomobile\.com' /etc/hosts 2>/dev/null; then
          hosts_ok=1
        fi
        echo "HOSTS_MOD=${'$'}hosts_mod"
        echo "HOSTS_OK=${'$'}hosts_ok"
        echo "PDNS_MODE=$(settings get global private_dns_mode 2>/dev/null)"

        loc_wl=$(settings get global location_background_throttle_package_whitelist 2>/dev/null)
        paired_loc=$(settings get global obtain_paired_device_location 2>/dev/null)
        find_ble=$(settings get system pref.find.ble.config 2>/dev/null)
        loc_ok=1
        if [ -n "${'$'}loc_wl" ] && [ "${'$'}loc_wl" != "null" ]; then loc_ok=0; fi
        if [ "${'$'}paired_loc" != "0" ]; then loc_ok=0; fi
        if [ -n "${'$'}find_ble" ] && [ "${'$'}find_ble" != "null" ] && ! echo "${'$'}find_ble" | grep -q '"switchStatus":0'; then loc_ok=0; fi
        echo "LOC_OK=${'$'}loc_ok"

        cm_tot=0; cm_applist=0; cm_lan=0
        for p in $commercialList; do
          if echo "${'$'}enabled_pkgs" | grep -qx "package:${'$'}p"; then
            cm_tot=$((cm_tot + 1))
            op1=$(cmd appops get "${'$'}p" GET_INSTALLED_APPS 2>/dev/null | tr '\n' ' ')
            echo "${'$'}op1" | grep -qE 'ignore|deny' || cm_applist=$((cm_applist + 1))
            op2=$(cmd appops get "${'$'}p" ACCESS_LOCAL_NETWORK 2>/dev/null | tr '\n' ' ')
            echo "${'$'}op2" | grep -qE 'ignore|deny' || cm_lan=$((cm_lan + 1))
          fi
        done
        echo "CM_TOT=${'$'}cm_tot"
        echo "CM_APPLIST=${'$'}cm_applist"
        echo "CM_LAN=${'$'}cm_lan"

        ms_inst=0; ms_allow=0
        for p in $motionPkgs; do
          if echo "${'$'}enabled_pkgs" | grep -qx "package:${'$'}p"; then
            ms_inst=$((ms_inst + 1))
            op=$(cmd appops get "${'$'}p" DIRECTION_SENSORS 2>/dev/null | tr '\n' ' ')
            echo "${'$'}op" | grep -qE 'ignore|deny' || ms_allow=$((ms_allow + 1))
          fi
        done
        echo "MS_INST=${'$'}ms_inst"
        echo "MS_ALLOW=${'$'}ms_allow"
    """.trimIndent()
    val raw = runRoot(script) ?: return PrivacySnapshot(hasRoot = false)
    val values = raw.lineSequence()
        .mapNotNull { line ->
            val idx = line.indexOf('=')
            if (idx > 0) line.substring(0, idx).trim() to line.substring(idx + 1).trim() else null
        }
        .toMap()
    if (values["UID"] != "0") return PrivacySnapshot(hasRoot = false)

    val prefs = ctx.settingsPrefs()
    return PrivacySnapshot(
        hasRoot = true,
        carrierInstalledCount = values["CARRIER_INST"]?.toIntOrNull() ?: 0,
        carrierActiveCount = values["CARRIER_ACT"]?.toIntOrNull() ?: 0,
        vendorActiveCount = values["VENDOR_ACT"]?.toIntOrNull() ?: 0,
        vendorBgAllowedCount = values["VBG_ALLOW"]?.toIntOrNull() ?: 0,
        vendorBgInstalledCount = values["VBG_INST"]?.toIntOrNull() ?: 0,
        telemetrySettingsOpenCount = values["TELEM_OPEN"]?.toIntOrNull() ?: 0,
        privacyHostsModuleInstalled = values["HOSTS_MOD"] == "1",
        privacyHostsActive = values["HOSTS_OK"] == "1",
        privateDnsHostname = values["PDNS_MODE"] == "hostname",
        bgLocationTightened = values["LOC_OK"] == "1",
        commercialAppListOpenCount = values["CM_APPLIST"]?.toIntOrNull() ?: 0,
        commercialLanOpenCount = values["CM_LAN"]?.toIntOrNull() ?: 0,
        commercialInstalledCount = values["CM_TOT"]?.toIntOrNull() ?: 0,
        motionSensorInstalledCount = values["MS_INST"]?.toIntOrNull() ?: 0,
        motionSensorAllowedCount = values["MS_ALLOW"]?.toIntOrNull() ?: 0,
        globalClipboardBlocked = !prefs.getStringSet(PREF_GLOBAL_CLIPBOARD_BLOCKED_PKGS, emptySet()).isNullOrEmpty(),
    )
}

private fun buildPrivacyScanItems(ctx: Context, s: PrivacySnapshot): List<PrivacyScanItem> {
    if (!s.hasRoot) {
        return listOf(
            PrivacyScanItem(
                id = "no_root",
                title = ctx.getString(R.string.battery_scan_root_title),
                summary = ctx.getString(R.string.privacy_scan_root_warn),
                severity = BatteryScanSeverity.WARN,
            ),
        )
    }
    val items = mutableListOf<PrivacyScanItem>()

    // 1. 三大运营商遥测包（单独成项、统一诊断、统一移除）
    if (s.carrierInstalledCount > 0) {
        items += if (s.carrierActiveCount == 0) {
            PrivacyScanItem(
                id = "carrier_telemetry",
                title = ctx.getString(R.string.privacy_scan_carrier_title),
                summary = ctx.getString(R.string.privacy_scan_carrier_ok),
                severity = BatteryScanSeverity.PASS,
            )
        } else {
            PrivacyScanItem(
                id = "carrier_telemetry",
                title = ctx.getString(R.string.privacy_scan_carrier_title),
                summary = ctx.getString(R.string.privacy_scan_carrier_warn, s.carrierActiveCount),
                severity = BatteryScanSeverity.WARN,
                quickFix = PrivacyQuickFix.DISABLE_CARRIER_TELEMETRY,
            )
        }
    }

    // 2. 厂商统计与静默更新组件
    items += if (s.vendorActiveCount == 0) {
        PrivacyScanItem(
            id = "vendor_telemetry",
            title = ctx.getString(R.string.privacy_scan_vendor_title),
            summary = ctx.getString(R.string.privacy_scan_vendor_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        PrivacyScanItem(
            id = "vendor_telemetry",
            title = ctx.getString(R.string.privacy_scan_vendor_title),
            summary = ctx.getString(R.string.privacy_scan_vendor_warn, s.vendorActiveCount),
            severity = BatteryScanSeverity.WARN,
            quickFix = PrivacyQuickFix.DISABLE_VENDOR_TELEMETRY,
        )
    }

    // 3. 厂商内置服务后台压制
    if (s.vendorBgInstalledCount > 0) {
        items += if (s.vendorBgAllowedCount == 0) {
            PrivacyScanItem(
                id = "vendor_bg",
                title = ctx.getString(R.string.privacy_scan_vbg_title),
                summary = ctx.getString(R.string.privacy_scan_vbg_ok),
                severity = BatteryScanSeverity.PASS,
            )
        } else {
            PrivacyScanItem(
                id = "vendor_bg",
                title = ctx.getString(R.string.privacy_scan_vbg_title),
                summary = ctx.getString(R.string.privacy_scan_vbg_warn, s.vendorBgAllowedCount),
                severity = BatteryScanSeverity.WARN,
                quickFix = PrivacyQuickFix.SUPPRESS_VENDOR_BG,
            )
        }
    }

    // 4. 系统遥测与 APK 云端上传
    items += if (s.telemetrySettingsOpenCount == 0) {
        PrivacyScanItem(
            id = "system_telemetry",
            title = ctx.getString(R.string.privacy_scan_sys_title),
            summary = ctx.getString(R.string.privacy_scan_sys_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        PrivacyScanItem(
            id = "system_telemetry",
            title = ctx.getString(R.string.privacy_scan_sys_title),
            summary = ctx.getString(R.string.privacy_scan_sys_warn, s.telemetrySettingsOpenCount),
            severity = BatteryScanSeverity.WARN,
            quickFix = PrivacyQuickFix.DISABLE_SYSTEM_TELEMETRY_SETTINGS,
        )
    }

    // 5. 隐私域名拦截（Hosts / 私人 DNS）
    items += if (s.privacyHostsActive || s.privateDnsHostname) {
        val summary = when {
            s.privacyHostsActive && s.privateDnsHostname -> ctx.getString(R.string.privacy_scan_dns_ok_both)
            s.privacyHostsActive -> ctx.getString(R.string.privacy_scan_dns_ok_hosts)
            else -> ctx.getString(R.string.privacy_scan_dns_ok_dot)
        }
        PrivacyScanItem(
            id = "domain_block",
            title = ctx.getString(R.string.privacy_scan_dns_title),
            summary = summary,
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        PrivacyScanItem(
            id = "domain_block",
            title = ctx.getString(R.string.privacy_scan_dns_title),
            summary = if (s.privacyHostsModuleInstalled) {
                ctx.getString(R.string.privacy_scan_dns_warn_mod)
            } else {
                ctx.getString(R.string.privacy_scan_dns_warn)
            },
            severity = BatteryScanSeverity.WARN,
            quickFix = PrivacyQuickFix.ENABLE_PRIVACY_HOSTS,
        )
    }

    // 6 & 7. 商业应用读取应用列表与扫描局域网
    if (s.commercialInstalledCount > 0) {
        items += if (s.commercialAppListOpenCount == 0) {
            PrivacyScanItem(
                id = "applist",
                title = ctx.getString(R.string.privacy_scan_applist_title),
                summary = ctx.getString(R.string.privacy_scan_applist_ok),
                severity = BatteryScanSeverity.PASS,
            )
        } else {
            PrivacyScanItem(
                id = "applist",
                title = ctx.getString(R.string.privacy_scan_applist_title),
                summary = ctx.getString(R.string.privacy_scan_applist_warn, s.commercialAppListOpenCount),
                severity = BatteryScanSeverity.WARN,
                quickFix = PrivacyQuickFix.BLOCK_COMMERCIAL_APP_LIST,
            )
        }

        items += if (s.commercialLanOpenCount == 0) {
            PrivacyScanItem(
                id = "lan_access",
                title = ctx.getString(R.string.privacy_scan_lan_title),
                summary = ctx.getString(R.string.privacy_scan_lan_ok),
                severity = BatteryScanSeverity.PASS,
            )
        } else {
            PrivacyScanItem(
                id = "lan_access",
                title = ctx.getString(R.string.privacy_scan_lan_title),
                summary = ctx.getString(R.string.privacy_scan_lan_warn, s.commercialLanOpenCount),
                severity = BatteryScanSeverity.WARN,
                quickFix = PrivacyQuickFix.BLOCK_COMMERCIAL_LAN,
            )
        }
    }

    // 8. 商业应用动作与方向传感器
    if (s.motionSensorInstalledCount > 0) {
        items += if (s.motionSensorAllowedCount == 0) {
            PrivacyScanItem(
                id = "motion_sensor",
                title = ctx.getString(R.string.privacy_scan_sensor_title),
                summary = ctx.getString(R.string.privacy_scan_sensor_ok),
                severity = BatteryScanSeverity.PASS,
            )
        } else {
            PrivacyScanItem(
                id = "motion_sensor",
                title = ctx.getString(R.string.privacy_scan_sensor_title),
                summary = ctx.getString(R.string.privacy_scan_sensor_warn, s.motionSensorAllowedCount),
                severity = BatteryScanSeverity.WARN,
                quickFix = PrivacyQuickFix.RESTRICT_MOTION_SENSORS,
            )
        }
    }
    return items
}

private fun applyPackagesUninstallFirst(
    ctx: Context,
    prefKey: String,
    packages: List<String>,
    remove: Boolean,
): Boolean {
    val prefs = ctx.settingsPrefs()
    return if (remove) {
        val pkgs = packages.joinToString(" ")
        val script = """
            installed=$(pm list packages --user 0 2>/dev/null)
            enabled=$(pm list packages -e --user 0 2>/dev/null)
            changed=""
            for p in $pkgs; do
              if echo "${'$'}installed" | grep -qx "package:${'$'}p"; then
                if pm uninstall --user 0 "${'$'}p" >/dev/null 2>&1; then
                  changed="${'$'}changed ${'$'}p"
                elif echo "${'$'}enabled" | grep -qx "package:${'$'}p"; then
                  pm disable-user --user 0 "${'$'}p" >/dev/null 2>&1 && changed="${'$'}changed ${'$'}p"
                fi
              fi
            done
            echo "CHANGED=${'$'}changed"
        """.trimIndent()
        val raw = runRoot(script) ?: return false
        val newlyChanged = raw.lineSequence()
            .firstOrNull { it.startsWith("CHANGED=") }
            ?.removePrefix("CHANGED=")
            ?.split(' ')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        if (newlyChanged.isNotEmpty()) {
            val merged = prefs.getStringSet(prefKey, emptySet()).orEmpty() + newlyChanged
            prefs.edit().putStringSet(prefKey, merged).apply()
        }
        true
    } else {
        val saved = prefs.getStringSet(prefKey, emptySet()).orEmpty()
        val targets = if (saved.isNotEmpty()) saved.toList() else packages
        val pkgs = targets.joinToString(" ")
        val script = """
            all_pkgs=$(pm list packages -u 2>/dev/null)
            for p in $pkgs; do
              if echo "${'$'}all_pkgs" | grep -qx "package:${'$'}p"; then
                pm install-existing --user 0 "${'$'}p" >/dev/null 2>&1 || true
                pm enable --user 0 "${'$'}p" >/dev/null 2>&1 || pm enable "${'$'}p" >/dev/null 2>&1 || true
              fi
            done
        """.trimIndent()
        val ok = runRoot(script) != null
        if (ok) prefs.edit().remove(prefKey).apply()
        ok
    }
}

private fun applyCarrierTelemetryDisabled(ctx: Context, disable: Boolean): Boolean =
    applyPackagesUninstallFirst(ctx, PREF_DISABLED_CARRIER_PKGS, CARRIER_TELEMETRY_PACKAGES, disable)

private fun applyVendorTelemetryDisabled(ctx: Context, disable: Boolean): Boolean =
    applyPackagesUninstallFirst(ctx, PREF_DISABLED_VENDOR_PKGS, VENDOR_TELEMETRY_PACKAGES, disable)

private fun setPrivacyPersistFlag(ctx: Context, key: String, value: Boolean) {
    ctx.settingsPrefs().edit().putBoolean(key, value).apply()
}

private fun applyVendorBgSuppressed(ctx: Context, suppress: Boolean): Boolean {
    val mode = if (suppress) "ignore" else "allow"
    val pkgs = VENDOR_BG_SUPPRESS_PACKAGES.joinToString(" ")
    val ok = runRoot(
        """
        for p in $pkgs; do
          if pm path "${'$'}p" >/dev/null 2>&1; then
            cmd appops set "${'$'}p" RUN_IN_BACKGROUND $mode 2>/dev/null || true
            cmd appops set "${'$'}p" RUN_ANY_IN_BACKGROUND $mode 2>/dev/null || true
          fi
        done
        """.trimIndent(),
    ) != null
    if (ok) setPrivacyPersistFlag(ctx, PREF_PERSIST_VENDOR_BG, suppress)
    return ok
}

private fun stagePrivacyHostsAssets(ctx: Context): File? = runCatching {
    val stageDir = File(ctx.cacheDir, "privacy_hosts_stage")
    if (stageDir.exists()) stageDir.deleteRecursively()
    stageDir.mkdirs()
    for (name in PRIVACY_HOSTS_ASSET_FILES) {
        ctx.assets.open("privacy_hosts/$name").use { input ->
            File(stageDir, name).outputStream().use { output ->
                input.copyTo(output)
            }
        }
    }
    stageDir
}.getOrNull()

private fun applyPrivacyHostsModule(ctx: Context, enable: Boolean): Boolean {
    return if (enable) {
        val stageDir = stagePrivacyHostsAssets(ctx) ?: return false
        val src = stageDir.absolutePath
        val script = """
            if [ -d /data/adb/modules ]; then
              MODDIR="$PRIVACY_HOSTS_MODDIR"
              OLD="$PRIVACY_HOSTS_FALLBACK_DIR"
            else
              MODDIR="$PRIVACY_HOSTS_FALLBACK_DIR"
              OLD="$PRIVACY_HOSTS_MODDIR"
            fi
            umount /system/etc/hosts 2>/dev/null || umount -l /system/etc/hosts 2>/dev/null || umount /etc/hosts 2>/dev/null || true
            rm -rf "${'$'}OLD" "$PRIVACY_HOSTS_LEGACY_MODDIR" "$PRIVACY_HOSTS_LEGACY_FALLBACK_DIR" 2>/dev/null || true
            mkdir -p "${'$'}MODDIR"
            for f in module.prop common.sh action.sh service.sh post-fs-data.sh late-load.sh uninstall.sh hosts.rules; do
              cp "$src/${'$'}f" "${'$'}MODDIR/${'$'}f"
            done
            touch "${'$'}MODDIR/skip_mount"
            rm -f "${'$'}MODDIR/disable" "${'$'}MODDIR/remove" 2>/dev/null || true
            chown -R 0:0 "${'$'}MODDIR" 2>/dev/null || true
            chmod 0644 "${'$'}MODDIR/module.prop" "${'$'}MODDIR/hosts.rules" "${'$'}MODDIR/skip_mount" 2>/dev/null || true
            chmod 0755 "${'$'}MODDIR/common.sh" "${'$'}MODDIR/action.sh" "${'$'}MODDIR/service.sh" "${'$'}MODDIR/post-fs-data.sh" "${'$'}MODDIR/late-load.sh" "${'$'}MODDIR/uninstall.sh" 2>/dev/null || true
            sh "${'$'}MODDIR/action.sh" >/dev/null 2>&1
        """.trimIndent()
        val ok = runRoot(script) != null
        stageDir.deleteRecursively()
        ok
    } else {
        val script = """
            umount /system/etc/hosts 2>/dev/null || umount -l /system/etc/hosts 2>/dev/null || umount /etc/hosts 2>/dev/null || true
            rm -rf "$PRIVACY_HOSTS_MODDIR" "$PRIVACY_HOSTS_FALLBACK_DIR" "$PRIVACY_HOSTS_LEGACY_MODDIR" "$PRIVACY_HOSTS_LEGACY_FALLBACK_DIR" 2>/dev/null || true
        """.trimIndent()
        runRoot(script) != null
    }
}

private fun buildSystemTelemetryDisabledCmd(disabled: Boolean): String {
    val v = if (disabled) 0 else 1
    val consent = if (disabled) -1 else 1
    val extra = if (disabled) {
        "settings put secure utrace_hlog_config_cloud '$UTRACE_DISABLED_JSON'"
    } else {
        "settings delete secure utrace_hlog_config_cloud"
    }
    return """
        settings put global upload_apk_enable $v
        settings put global oplus_customize_system_stable_plan_switch $v
        settings put global send_action_app_error $v
        settings put global package_verifier_user_consent $consent
        settings put global activity_starts_logging_enabled $v
        settings put global global.wifi.heytap.support $v
        settings put global oplus_customize_wifi_smart_connect $v
        settings put secure operation_manual_recommended_settings $v
        settings put secure system_safe_guard $v
        settings put system oplus_customize_cta_auto_update_virus $v
        settings put system oplus_customize_cta_update_pictorial $v
        settings put system oplus_customize_cta_update_service $v
        settings put system oplus_customize_cta_user_experience $v
        settings put system number_recognition_experience_improvement_switch $v
        $extra
    """.trimIndent()
}

private fun applySystemTelemetryDisabled(ctx: Context, disabled: Boolean): Boolean {
    val ok = runRoot(buildSystemTelemetryDisabledCmd(disabled)) != null
    if (ok) setPrivacyPersistFlag(ctx, PREF_PERSIST_SYS_TELEM, disabled)
    return ok
}

private fun buildBgLocationTightenedCmd(tighten: Boolean): String =
    if (tighten) {
        """
        settings put global location_background_throttle_package_whitelist ""
        settings put global obtain_paired_device_location 0
        settings put system pref.find.ble.config '$FIND_BLE_DISABLED_JSON'
        cmd appops set com.oplus.location RUN_IN_BACKGROUND ignore 2>/dev/null || true
        cmd appops set com.oplus.location RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true
        """.trimIndent()
    } else {
        """
        settings delete global location_background_throttle_package_whitelist
        settings put global obtain_paired_device_location 1
        settings delete system pref.find.ble.config
        cmd appops set com.oplus.location RUN_IN_BACKGROUND allow 2>/dev/null || true
        cmd appops set com.oplus.location RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
        """.trimIndent()
    }

private fun applyBgLocationTightened(ctx: Context, tighten: Boolean): Boolean {
    val ok = runRoot(buildBgLocationTightenedCmd(tighten)) != null
    if (ok) setPrivacyPersistFlag(ctx, PREF_PERSIST_BG_LOC, tighten)
    return ok
}

private fun applyCommercialAppOp(ctx: Context, op: String, persistKey: String, block: Boolean): Boolean {
    val mode = if (block) "ignore" else "default"
    val pkgs = COMMERCIAL_PRIVACY_PACKAGES.joinToString(" ")
    val ok = runRoot(
        """
        for p in $pkgs; do
          if pm path "${'$'}p" >/dev/null 2>&1; then
            cmd appops set "${'$'}p" $op $mode 2>/dev/null || true
            cmd appops set --uid "${'$'}p" $op $mode 2>/dev/null || true
          fi
        done
        """.trimIndent(),
    ) != null
    if (ok) setPrivacyPersistFlag(ctx, persistKey, block)
    return ok
}

private fun applyMotionSensorsBlocked(ctx: Context, blocked: Boolean): Boolean {
    val mode = if (blocked) "ignore" else "default"
    val pkgs = COMMERCIAL_PRIVACY_PACKAGES.joinToString(" ")
    val ok = runRoot(
        """
        for p in $pkgs; do
          if pm path "${'$'}p" >/dev/null 2>&1; then
            cmd appops set "${'$'}p" DIRECTION_SENSORS $mode 2>/dev/null || true
            cmd appops set --uid "${'$'}p" DIRECTION_SENSORS $mode 2>/dev/null || true
          fi
        done
        """.trimIndent(),
    ) != null
    if (ok) setPrivacyPersistFlag(ctx, PREF_PERSIST_MOTION_SENSOR, blocked)
    return ok
}

internal fun buildPersistedPrivacyShell(ctx: Context, delayedOnly: Boolean = false): String {
    val prefs = ctx.settingsPrefs()
    val cmds = mutableListOf<String>()
    if (!delayedOnly) {
        if (prefs.getBoolean(PREF_PERSIST_SYS_TELEM, false)) {
            cmds += buildSystemTelemetryDisabledCmd(true)
        }
        if (prefs.getBoolean(PREF_PERSIST_VENDOR_BG, false)) {
            val pkgs = VENDOR_BG_SUPPRESS_PACKAGES.joinToString(" ")
            cmds += "for p in $pkgs; do pm path \"\$p\" >/dev/null 2>&1 && { cmd appops set \"\$p\" RUN_IN_BACKGROUND ignore 2>/dev/null || true; cmd appops set \"\$p\" RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true; }; done"
        }
        if (prefs.getBoolean(PREF_PERSIST_COMMERCIAL_APPLIST, false)) {
            val pkgs = COMMERCIAL_PRIVACY_PACKAGES.joinToString(" ")
            cmds += "for p in $pkgs; do pm path \"\$p\" >/dev/null 2>&1 && { cmd appops set \"\$p\" GET_INSTALLED_APPS ignore 2>/dev/null || true; cmd appops set --uid \"\$p\" GET_INSTALLED_APPS ignore 2>/dev/null || true; }; done"
        }
        if (prefs.getBoolean(PREF_PERSIST_COMMERCIAL_LAN, false)) {
            val pkgs = COMMERCIAL_PRIVACY_PACKAGES.joinToString(" ")
            cmds += "for p in $pkgs; do pm path \"\$p\" >/dev/null 2>&1 && { cmd appops set \"\$p\" ACCESS_LOCAL_NETWORK ignore 2>/dev/null || true; cmd appops set --uid \"\$p\" ACCESS_LOCAL_NETWORK ignore 2>/dev/null || true; }; done"
        }
        if (prefs.getBoolean(PREF_PERSIST_MOTION_SENSOR, false)) {
            val pkgs = COMMERCIAL_PRIVACY_PACKAGES.joinToString(" ")
            cmds += "for p in $pkgs; do pm path \"\$p\" >/dev/null 2>&1 && { cmd appops set \"\$p\" DIRECTION_SENSORS ignore 2>/dev/null || true; cmd appops set --uid \"\$p\" DIRECTION_SENSORS ignore 2>/dev/null || true; }; done"
        }
    }
    if (prefs.getBoolean(PREF_PERSIST_BG_LOC, false)) {
        cmds += buildBgLocationTightenedCmd(true)
    }
    return cmds.joinToString("\n")
}

private fun listAllThirdPartyPackages(selfPackage: String): List<String>? {
    val raw = runRoot("pm list packages -3 2>/dev/null") ?: return null
    return raw.lineSequence()
        .map { it.removePrefix("package:").trim() }
        .filter { it.isNotEmpty() && it != selfPackage }
        .toList()
}

private fun applyGlobalClipboardBlocked(ctx: Context, block: Boolean): Boolean {
    val prefs = ctx.settingsPrefs()
    return if (block) {
        val pkgs = listAllThirdPartyPackages(ctx.packageName) ?: return false
        if (pkgs.isEmpty()) return true
        val cmd = pkgs.joinToString("; ") { p ->
            "cmd appops set '$p' READ_CLIPBOARD ignore 2>/dev/null || true"
        }
        val ok = runRoot(cmd) != null
        if (ok) prefs.edit().putStringSet(PREF_GLOBAL_CLIPBOARD_BLOCKED_PKGS, pkgs.toSet()).apply()
        ok
    } else {
        val saved = prefs.getStringSet(PREF_GLOBAL_CLIPBOARD_BLOCKED_PKGS, emptySet()).orEmpty()
        val pkgs = if (saved.isNotEmpty()) saved.toList() else (listAllThirdPartyPackages(ctx.packageName) ?: return false)
        val cmd = pkgs.joinToString("; ") { p ->
            "cmd appops set '$p' READ_CLIPBOARD default 2>/dev/null || true"
        }
        val ok = runRoot(cmd) != null
        if (ok) prefs.edit().remove(PREF_GLOBAL_CLIPBOARD_BLOCKED_PKGS).apply()
        ok
    }
}

@Composable
internal fun PrivacyProtectionScreen(
    onBack: () -> Unit,
    showBack: Boolean = true,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val listScroll = rememberSettingsListScroll(listState)
    var snapshot by remember { mutableStateOf<PrivacySnapshot?>(null) }
    var scanning by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    fun rescan() {
        scope.launch {
            scanning = true
            snapshot = null
            val result = withContext(Dispatchers.IO) { scanPrivacySnapshot(ctx) }
            snapshot = result
            scanning = false
        }
    }

    fun runAction(action: () -> Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) { action() }
            if (!ok) {
                Toast.makeText(ctx, R.string.ui_root_denied, Toast.LENGTH_SHORT).show()
            }
            snapshot = withContext(Dispatchers.IO) { scanPrivacySnapshot(ctx) }
            busy = false
        }
    }

    LaunchedEffect(Unit) { rescan() }

    val current = snapshot
    val scanItems = remember(current) { current?.let { buildPrivacyScanItems(ctx, it) }.orEmpty() }
    val warnCount = scanItems.count { it.severity == BatteryScanSeverity.WARN }

    Scaffold(
        topBar = {
            SettingsTopAppBar(
                title = stringResource(R.string.privacy_opt_title),
                titleTag = "BETA",
                scrollBehavior = listScroll.appBar,
                navigationIcon = if (showBack) {
                    {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = COUIIcons.Back,
                                contentDescription = stringResource(R.string.ui_back),
                                tint = COUITheme.colorScheme.onSurface,
                                modifier = Modifier.size(SETTINGS_BACK_ICON),
                            )
                        }
                    }
                } else {
                    null
                },
                actions = { RestartMenu(ctx) },
            )
        },
    ) { padding ->
        SettingsLazyColumn(
            scroll = listScroll,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            item {
                val header = when {
                    scanning && current == null -> stringResource(R.string.privacy_opt_group_scan_running)
                    current == null || !current.hasRoot -> stringResource(R.string.privacy_opt_group_scan)
                    warnCount == 0 -> stringResource(R.string.privacy_opt_group_scan_all_ok)
                    else -> stringResource(R.string.privacy_opt_group_scan_warns, warnCount)
                }
                ScanGroupHeader(
                    title = header,
                    showRescan = !scanning && !busy,
                    onRescan = { rescan() },
                )
            }

            item {
                SettingsCard {
                    if (current == null) {
                        BatteryScanRow(
                            title = stringResource(R.string.privacy_opt_scanning_title),
                            summary = stringResource(R.string.privacy_opt_scanning_summary),
                            severity = BatteryScanSeverity.NEUTRAL,
                            actionLabel = null,
                            enabled = false,
                            onClick = null,
                        )
                    } else {
                        scanItems.forEachIndexed { index, item ->
                            if (index > 0) SettingsItemDivider(startInset = SETTINGS_CATEGORY_TEXT_START)
                            val clickable = item.quickFix != PrivacyQuickFix.NONE && !busy
                            val actionText = if (item.quickFix != PrivacyQuickFix.NONE) {
                                stringResource(R.string.battery_scan_fix_action)
                            } else {
                                null
                            }
                            BatteryScanRow(
                                title = item.title,
                                summary = item.summary,
                                severity = item.severity,
                                actionLabel = actionText,
                                enabled = clickable,
                                onClick = if (clickable) {
                                    {
                                        when (item.quickFix) {
                                            PrivacyQuickFix.DISABLE_CARRIER_TELEMETRY ->
                                                runAction { applyCarrierTelemetryDisabled(ctx, true) }
                                            PrivacyQuickFix.DISABLE_VENDOR_TELEMETRY ->
                                                runAction { applyVendorTelemetryDisabled(ctx, true) }
                                            PrivacyQuickFix.SUPPRESS_VENDOR_BG ->
                                                runAction { applyVendorBgSuppressed(ctx, true) }
                                            PrivacyQuickFix.DISABLE_SYSTEM_TELEMETRY_SETTINGS ->
                                                runAction { applySystemTelemetryDisabled(ctx, true) }
                                            PrivacyQuickFix.ENABLE_PRIVACY_HOSTS ->
                                                runAction { applyPrivacyHostsModule(ctx, true) }
                                            PrivacyQuickFix.BLOCK_COMMERCIAL_APP_LIST ->
                                                runAction { applyCommercialAppOp(ctx, "GET_INSTALLED_APPS", PREF_PERSIST_COMMERCIAL_APPLIST, true) }
                                            PrivacyQuickFix.BLOCK_COMMERCIAL_LAN ->
                                                runAction { applyCommercialAppOp(ctx, "ACCESS_LOCAL_NETWORK", PREF_PERSIST_COMMERCIAL_LAN, true) }
                                            PrivacyQuickFix.RESTRICT_MOTION_SENSORS ->
                                                runAction { applyMotionSensorsBlocked(ctx, true) }
                                            PrivacyQuickFix.NONE -> Unit
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }

            item { SettingsSmallTitle(text = stringResource(R.string.privacy_opt_group_switches)) }

            item {
                val enabled = current?.hasRoot == true && !busy
                SettingsCard(bottomGap = 0.dp) {
                    if (current?.carrierInstalledCount != 0) {
                        SettingsSwitchPreference(
                            checked = current != null && current.carrierActiveCount == 0,
                            onCheckedChange = { target -> runAction { applyCarrierTelemetryDisabled(ctx, target) } },
                            title = stringResource(R.string.privacy_sw_carrier_title),
                            enabled = enabled,
                        )
                        SettingsItemDivider()
                    }
                    SettingsSwitchPreference(
                        checked = current != null && current.telemetrySettingsOpenCount == 0,
                        onCheckedChange = { target -> runAction { applySystemTelemetryDisabled(ctx, target) } },
                        title = stringResource(R.string.privacy_sw_sys_title),
                        developerConfirmedSubtitle = stringResource(R.string.privacy_sw_sys_sub),
                        enabled = enabled,
                    )
                    SettingsItemDivider()
                    SettingsSwitchPreference(
                        checked = current != null && current.vendorActiveCount == 0,
                        onCheckedChange = { target -> runAction { applyVendorTelemetryDisabled(ctx, target) } },
                        title = stringResource(R.string.privacy_sw_vendor_title),
                        developerConfirmedSubtitle = stringResource(R.string.privacy_sw_vendor_sub),
                        enabled = enabled,
                    )
                    if (current?.vendorBgInstalledCount != 0) {
                        SettingsItemDivider()
                        SettingsSwitchPreference(
                            checked = current != null && current.vendorBgAllowedCount == 0,
                            onCheckedChange = { target -> runAction { applyVendorBgSuppressed(ctx, target) } },
                            title = stringResource(R.string.privacy_sw_vbg_title),
                            enabled = enabled,
                        )
                    }
                    if (current?.commercialInstalledCount != 0) {
                        SettingsItemDivider()
                        SettingsSwitchPreference(
                            checked = current != null && current.commercialAppListOpenCount == 0,
                            onCheckedChange = { target ->
                                runAction { applyCommercialAppOp(ctx, "GET_INSTALLED_APPS", PREF_PERSIST_COMMERCIAL_APPLIST, target) }
                            },
                            title = stringResource(R.string.privacy_sw_applist_title),
                            enabled = enabled,
                        )
                        SettingsItemDivider()
                        SettingsSwitchPreference(
                            checked = current != null && current.commercialLanOpenCount == 0,
                            onCheckedChange = { target ->
                                runAction { applyCommercialAppOp(ctx, "ACCESS_LOCAL_NETWORK", PREF_PERSIST_COMMERCIAL_LAN, target) }
                            },
                            title = stringResource(R.string.privacy_sw_lan_title),
                            enabled = enabled,
                        )
                    }
                    if (current?.motionSensorInstalledCount != 0) {
                        SettingsItemDivider()
                        SettingsSwitchPreference(
                            checked = current != null && current.motionSensorAllowedCount == 0,
                            onCheckedChange = { target -> runAction { applyMotionSensorsBlocked(ctx, target) } },
                            title = stringResource(R.string.privacy_sw_motion_sensor_title),
                            enabled = enabled,
                        )
                    }
                    SettingsItemDivider()
                    SettingsSwitchPreference(
                        checked = current?.globalClipboardBlocked == true,
                        onCheckedChange = { target -> runAction { applyGlobalClipboardBlocked(ctx, target) } },
                        title = stringResource(R.string.privacy_sw_global_clip_title),
                        enabled = enabled,
                    )
                }
                CommercialAppsDisclosureFooter()
            }

            item { SettingsSmallTitle(text = stringResource(R.string.privacy_opt_group_aggressive)) }

            item {
                val enabled = current?.hasRoot == true && !busy
                SettingsCard {
                    SettingsSwitchPreference(
                        checked = current?.privacyHostsActive == true,
                        onCheckedChange = { target -> runAction { applyPrivacyHostsModule(ctx, target) } },
                        title = stringResource(R.string.privacy_sw_hosts_title),
                        developerConfirmedSubtitle = stringResource(R.string.privacy_sw_hosts_sub),
                        enabled = enabled,
                    )
                    SettingsItemDivider()
                    SettingsSwitchPreference(
                        checked = current?.bgLocationTightened == true,
                        onCheckedChange = { target -> runAction { applyBgLocationTightened(ctx, target) } },
                        title = stringResource(R.string.privacy_sw_loc_title),
                        developerConfirmedSubtitle = stringResource(R.string.privacy_sw_loc_sub),
                        enabled = enabled,
                    )
                }
            }

            item { Box(Modifier.height(24.dp)) }
        }
    }
}
