package com.rikumi.colorosmod

import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val BATTERY_OPT_PAGE = "battery_optimization"

private const val PREF_SAVED_AOD_IMMEDIATE = "battery_opt_saved_aod_immediate"
private const val PREF_SAVED_AOD_ENERGY_SAVING = "battery_opt_saved_aod_energy_saving"
private const val PREF_SAVED_AOD_USER_SET_TIME = "battery_opt_saved_aod_user_set_time"

private const val PREF_PERSIST_NET_REC = "battery_opt_persist_netrec"
private const val PREF_PERSIST_SCAN_OFF = "battery_opt_persist_scan_off"
private const val PREF_PERSIST_WIFI_AUTO_SWITCH_OFF = "battery_opt_persist_wifi_auto_switch_off"
private const val PREF_PERSIST_FREEZER = "battery_opt_persist_freezer"
private const val PREF_PERSIST_REDUNDANT_GMS = "battery_opt_persist_redundant_gms"
private const val PREF_PERSIST_VERBOSE_LOGS = "battery_opt_persist_verbose_logs"
private const val PREF_PERSIST_AOD_NO_ALLDAY = "battery_opt_persist_aod_no_allday"
private const val PREF_PERSIST_RESIDUAL_AON = "battery_opt_persist_residual_aon"
private const val PREF_PERSIST_SMART_5G = "battery_opt_persist_smart5g"
private const val PREF_PERSIST_CLEAN_STALE_DOZE = "battery_opt_persist_clean_stale_doze"
private const val PREF_PERSIST_AGGRESSIVE_DOZE = "battery_opt_persist_aggressive_doze"
private const val PREF_PERSIST_FORCED_STANDBY = "battery_opt_persist_forced_standby"

private const val AGGRESSIVE_DOZE_CONSTANTS =
    "inactive_to=60000,sensing_to=0,locating_to=0,location_accuracy=20.0," +
        "motion_inactive_to=0,idle_after_inactive_to=0,idle_pending_to=60000," +
        "max_idle_pending_to=120000,idle_to=3600000,max_idle_to=21600000," +
        "light_after_inactive_to=60000,light_pre_idle_to=60000,light_idle_to=300000"

private const val AON_DISABLED_JSON =
    """{"aon_effect_switch":0,"aon_interval_time":"0.083","aon_rules":{"10":20,"15":25,"20":35,"30":45}}"""

private val SCAN_PASS_GREEN = Color(0xFF28B463)
private val SCAN_WARN_ORANGE = Color(0xFFF59E0B)

private val GMS_REDUNDANT_SERVICES = listOf(
    "com.google.android.gms/.cast.media.CastMediaRoute2ProviderService_Persistent",
    "com.google.android.gms/.cast.media.CastRemoteDisplayProviderService_Persistent",
    "com.google.android.gms/.cast.media.CastMediaRouteProviderService_Persistent",
    "com.google.android.gms/.cast.service.CastPersistentService_Persistent",
    "com.google.android.gms/.motionsicknessassist.persistent.MotionSicknessAssistPersistentService",
    "com.google.android.gms/.magictether.service.TetherService",
    "com.google.android.gms/.magictether.wifisync.WifiSyncService",
    "com.google.android.gms/.personalsafety.service.SndDetectionService",
    "com.google.android.gms/.personalsafety.service.PSAService",
    "com.google.android.gms/.personalsafety.service.PersonalSafetyService",
    "com.google.android.gms/.thunderbird.EmergencyPersistentService",
    "com.google.android.gms/.clearcut.debug.ClearcutDebugDumpService",
    "com.google.android.gms/.cast.devicesuggestions.SuggestionsProviderChimeraService",
    "com.google.android.gms/.nearby.presence.service.LifeCycleService",
    "com.google.android.gms/.remotegestures.api.RemoteGesturesService",
    "com.google.android.gms/.home.wifipresence.WifiPresencePersistentService",
    "com.google.android.gms/.crisisalerts.init.CrisisAlertsPersistentService",
    "com.google.android.gms/.dtdi.lifecycle.LifecycleService",
    "com.google.android.gms/.findmydevice.spot.bleadvertising.OfflineBeaconService_Persistent",
)

private val GMS_REDUNDANT_MATCH_KEYS = listOf(
    "CastMediaRoute2ProviderService_Persistent",
    "CastRemoteDisplayProviderService_Persistent",
    "CastMediaRouteProviderService_Persistent",
    "CastPersistentService_Persistent",
    "MotionSicknessAssistPersistentService",
    "TetherService",
    "WifiSyncService",
    "SndDetectionService",
    "PSAService",
    "PersonalSafetyService",
    "EmergencyPersistentService",
    "ClearcutDebugDumpService",
    "SuggestionsProviderChimeraService",
    "nearby.presence.service.LifeCycleService",
    "RemoteGesturesService",
    "WifiPresencePersistentService",
    "CrisisAlertsPersistentService",
    "dtdi.lifecycle.LifecycleService",
    "OfflineBeaconService_Persistent",
)

private val VERBOSE_LOG_TAGS = listOf(
    "MTKSST",
    "MtkPhoneSwitcher",
    "RmmNwAsyncHdlr",
    "RmmNwHdlr",
    "RmmNwNrtReqHdlr",
    "RmmNwRTReqHdlr",
    "RmmNwRatSwHdlr",
    "RmmNwReqHdlr",
    "RmmNwUrcHdlr",
    "AT",
    "NetworkTypeController",
    "TelephonyCountryDetector",
    "OplusDataNetworkControllerImpl",
    "sensors-hal",
    "SensorFeature",
    "light_iface",
    "CwbService",
    "CwbClient",
    "OriginChannel",
    "DeviceStatisticsService",
    "libnfc_nci",
    "AudioFlinger",
    "AudioTrack",
    "AudioRecord",
    "APM_AudioPolicyManager",
    "AudioPolicyManagerExtImpl",
    "AudioBoost",
    "GameAudioEffects",
    "PatchPanel",
    "APM",
    "OplusHansManager",
    "BluetoothQualityReportNativeCallback",
    "OplusWifiPowerStatsManager",
    "OplusBrightnessPhoneStateManager",
    "OStatsManager_Calc",
    "FusionLightNextGen",
    "vendor.oplus.hardware.wifi-aidl-service",
    "SDM",
    "Dpps",
    "QtiSurfaceFlingerExtension",
)

private val VERBOSE_WARN_LOG_TAGS = listOf(
    "APM::HwModule",
)

// System packages responsible for ColorOS Adaptive Modem Control (relax measurement,
// pause NR/LTE background scan while stationary, smart idle, 4G/5G ping-pong mitigation)
// and low-level telephony stacks whose absence causes polling loops or high radio drain.
private val CELLULAR_POWER_DEP_PACKAGES = listOf(
    "com.oplus.subsys",
    "com.oplus.nas.network",
    "com.oplus.nas.recovery",
    "com.oplus.networksense",
    "com.oplus.motionsense",
    "com.oplus.sense.netscore",
    "com.oplus.nhs",
    "com.oplus.framework.network.drs",
    "com.mediatek.telephony",
    "com.mediatek.MtkTelephonyServiceResOverlay",
    "vendor.mediatek.iwlanservice",
    "com.mediatek.datachannel.service",
    "com.mediatek.gbaservice",
)

// Wi-Fi and connectivity resource overlays whose removal degrades power parameters on both phones and tablets.
private val NETWORK_POWER_OVERLAY_PACKAGES = listOf(
    "com.android.wifi.resources.overlay.oplus",
    "com.android.connectivity.resources.overlay.oplus",
    "com.mediatek.wifi.system.resources.overlay",
    "com.mediatek.wifi.system.mainline.resources.overlay",
)

internal enum class BatteryScanSeverity { PASS, WARN, NEUTRAL }

private enum class BatteryQuickFix {
    NONE,
    DISABLE_ADB_WIFI,
    DISABLE_NET_REC,
    CLEAN_EMPTY_MULTIAPP,
    FIX_SCAN_AND_FREEZER,
    DISABLE_WIFI_AUTO_SWITCH,
    CLEAN_STALE_COMPANION,
    CLEAN_STALE_DOZE,
    DISABLE_REDUNDANT_GMS,
    REDUCE_VERBOSE_LOGS,
    ENABLE_CELLULAR_POWER_PKGS,
    DISABLE_RESIDUAL_AON,
    DISABLE_SMART_CHARGE_PROTECTION,
}

private data class BatteryScanItem(
    val id: String,
    val title: String,
    val summary: String? = null,
    val severity: BatteryScanSeverity,
    val quickFix: BatteryQuickFix = BatteryQuickFix.NONE,
)

private data class BatterySnapshot(
    val hasRoot: Boolean = false,
    val adbWifiEnabled: Boolean = false,
    val multicastLockCount: Int = 0,
    val networkRecDisabled: Boolean = false,
    val wifiScanAlwaysOff: Boolean = false,
    val bleScanAlwaysOff: Boolean = false,
    val wifiAutoSwitchOff: Boolean = false,
    val freezerEnabled: Boolean = false,
    val emptyMultiAppCount: Int = 0,
    val staleCompanionDevices: List<String> = emptyList(),
    val staleDozeCount: Int = 0,
    val otaInDozeWhitelist: Boolean = false,
    val gmsInstalled: Boolean = true,
    val runningRedundantGmsCount: Int = 0,
    val redundantGmsDisabled: Boolean = false,
    val verboseLogsReduced: Boolean = false,
    val verboseLogsOverridden: Boolean = false,
    val aonPackageMissing: Boolean = false,
    val residualAonActive: Boolean = false,
    val calendarMissingWithChargeProtection: Boolean = false,
    val aodAllDayEnabled: Boolean = false,
    val aodSwitchEnabled: Boolean = false,
    val hasCellular: Boolean = false,
    val lightSmart5gEnabled: Boolean = false,
    val cellularPowerPkgPresent: Boolean = false,
    val disabledCellularPowerPkgs: List<String> = emptyList(),
    val aggressiveDozeEnabled: Boolean = false,
    val forcedAppStandbyEnabled: Boolean = false,
)

internal val BatteryOptCategoryIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "BatteryOptCategoryIcon",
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
            moveTo(6.5f, 5.5f)
            horizontalLineTo(17.5f)
            arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
            verticalLineTo(19f)
            arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
            horizontalLineTo(6.5f)
            arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
            verticalLineTo(7.5f)
            arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
            close()
        }
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
        ) {
            moveTo(9.5f, 3f)
            horizontalLineTo(14.5f)
        }
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12.6f, 9f)
            lineTo(9.8f, 13.5f)
            horizontalLineTo(12.3f)
            lineTo(11.4f, 17.5f)
            lineTo(14.2f, 13f)
            horizontalLineTo(11.7f)
            close()
        }
    }.build()
}

internal val ScanPassCircleIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ScanPassCircleIcon",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(SCAN_PASS_GREEN), pathFillType = PathFillType.NonZero) {
            moveTo(12f, 2f)
            arcToRelative(10f, 10f, 0f, true, false, 0f, 20f)
            arcToRelative(10f, 10f, 0f, true, false, 0f, -20f)
            close()
        }
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(7.8f, 12.2f)
            lineTo(10.6f, 15.0f)
            lineTo(16.4f, 9.2f)
        }
    }.build()
}

internal val ScanWarnCircleIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ScanWarnCircleIcon",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(SCAN_WARN_ORANGE), pathFillType = PathFillType.NonZero) {
            moveTo(12f, 2f)
            arcToRelative(10f, 10f, 0f, true, false, 0f, 20f)
            arcToRelative(10f, 10f, 0f, true, false, 0f, -20f)
            close()
        }
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
        ) {
            moveTo(12f, 7.5f)
            verticalLineTo(13.2f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(12f, 15.6f)
            arcToRelative(1.25f, 1.25f, 0f, true, false, 0f, 2.5f)
            arcToRelative(1.25f, 1.25f, 0f, true, false, 0f, -2.5f)
            close()
        }
    }.build()
}

internal val ScanNeutralCircleIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ScanNeutralCircleIcon",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color(0xFF9CA3AF)), pathFillType = PathFillType.NonZero) {
            moveTo(12f, 2f)
            arcToRelative(10f, 10f, 0f, true, false, 0f, 20f)
            arcToRelative(10f, 10f, 0f, true, false, 0f, -20f)
            close()
        }
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
        ) {
            moveTo(8.5f, 12f)
            horizontalLineTo(15.5f)
        }
    }.build()
}

private fun scanBatterySnapshot(ctx: Context): BatterySnapshot {
    ensurePersistedOptimizationsForCurrentSystemServer(ctx)
    val hasCellular = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
    val gmsPattern = GMS_REDUNDANT_MATCH_KEYS.joinToString("|")
    val powerDepPackages = if (hasCellular) {
        CELLULAR_POWER_DEP_PACKAGES + NETWORK_POWER_OVERLAY_PACKAGES
    } else {
        NETWORK_POWER_OVERLAY_PACKAGES
    }
    val cellPowerPkgList = powerDepPackages.joinToString(" ")
    val script = """
        echo "UID=$(id -u)"
        echo "ADB_WIFI=$(settings get global adb_wifi_enabled 2>/dev/null)"
        echo "MCAST=$(dumpsys wifi 2>/dev/null | grep -c 'Multicaster{')"
        echo "NET_REC=$(settings get global network_recommendations_enabled 2>/dev/null)"
        echo "WIFI_SCAN=$(settings get global wifi_scan_always_enabled 2>/dev/null)"
        echo "BLE_SCAN=$(settings get global ble_scan_always_enabled 2>/dev/null)"
        echo "WIFI_AUTO_AP=$(settings get global wifi_auto_change_access_point 2>/dev/null)"
        echo "WIFI_AUTO_NET=$(settings get global wifi_auto_change_network 2>/dev/null)"
        echo "FREEZER=$(settings get global cached_apps_freezer 2>/dev/null)"
        echo "SMART5G=$(settings get system oplus.radio.light_smart5g_switch 2>/dev/null)"
        echo "AOD_SWITCH=$(settings get secure Setting_AodSwitchEnable 2>/dev/null)"
        echo "AOD_IMMED=$(settings get secure Setting_AodEnableImmediate 2>/dev/null)"
        empty_ma=0
        for u in 995 996 997 998 999; do
          if pm list users 2>/dev/null | grep -q "UserInfo{${'$'}u:"; then
            if [ -z "$(pm list packages -3 --user "${'$'}u" 2>/dev/null)" ]; then
              if pm list packages --user "${'$'}u" com.google.android.gms 2>/dev/null | grep -q com.google.android.gms || ps -ef 2>/dev/null | grep -q "u${'$'}{u}_.*com.google.android.gms"; then
                empty_ma=$((empty_ma + 1))
              fi
            fi
          fi
        done
        echo "EMPTY_MA=${'$'}empty_ma"
        bt_bonded=$(dumpsys bluetooth_manager 2>/dev/null | sed -n '/Bonded devices:/,/Other devices:/p')
        cdm_dump=$(dumpsys companiondevice 2>/dev/null)
        cdm_present=$(echo "${'$'}cdm_dump" | sed -n '/Companion Device Present:/,/Companion Device Application Controller:/p')
        cdm_list=$(cmd companiondevice list 0 2>/dev/null)
        [ -z "${'$'}cdm_list" ] && cdm_list=$(echo "${'$'}cdm_dump" | sed -n '/Companion Device Associations:/,/Last Removed Association:/p')
        stale_cdm_names=$(echo "${'$'}cdm_list" | grep 'Association{' | while IFS= read -r line; do
          echo "${'$'}line" | grep -q 'mNotifyOnDeviceNearby=true' || continue
          echo "${'$'}line" | grep -q 'mRevoked=true' && continue
          pkg=$(echo "${'$'}line" | sed -n "s/.*mPackageName='\([^']*\)'.*/\1/p")
          mac=$(echo "${'$'}line" | sed -n 's/.*mDeviceMacAddress=\([0-9a-fA-F:]*\).*/\1/p')
          name=$(echo "${'$'}line" | sed -n "s/.*mDisplayName='\([^']*\)'.*/\1/p")
          [ -z "${'$'}pkg" ] && continue
          [ -z "${'$'}name" ] && name="${'$'}mac"
          [ -z "${'$'}name" ] && name="${'$'}pkg"
          if ! pm path "${'$'}pkg" >/dev/null 2>&1; then
            echo "${'$'}name"
            continue
          fi
          if echo "${'$'}line" | grep -q 'mLastTimeConnectedMs=None'; then
            if [ -n "${'$'}mac" ]; then
              mac_tail=$(echo "${'$'}mac" | awk -F: '{print toupper(${'$'}(NF-1)":"${'$'}NF)}')
              echo "${'$'}cdm_present" | grep -qi "${'$'}mac" && continue
              echo "${'$'}bt_bonded" | grep -i "${'$'}mac_tail" | grep -qE 'ACL BR/EDR:Y|LE:Y' && continue
            fi
            echo "${'$'}name"
          fi
        done | tr '\n' '|')
        echo "STALE_CDM_NAMES=${'$'}stale_cdm_names"
        stale_doze=0
        ota_doze=0
        for p in $(dumpsys deviceidle 2>/dev/null | sed -n '/Whitelist user apps:/,/Whitelist (except idle)/p' | grep '^    ' | tr -d ' '); do
          [ "${'$'}p" = "com.oplus.ota" ] && ota_doze=1
          pm path "${'$'}p" >/dev/null 2>&1 || stale_doze=$((stale_doze + 1))
        done
        echo "STALE_DOZE=${'$'}stale_doze"
        echo "OTA_DOZE=${'$'}ota_doze"
        echo "DOZE_CONST=$(settings get global device_idle_constants 2>/dev/null)"
        echo "FORCED_STANDBY=$(settings get global forced_app_standby_enabled 2>/dev/null)"
        if pm path com.google.android.gms >/dev/null 2>&1; then
          echo "GMS_INST=1"
          echo "GMS_RUN=$(dumpsys activity services com.google.android.gms 2>/dev/null | grep 'ServiceRecord{' | grep -cE '$gmsPattern')"
          echo "GMS_DIS=$(dumpsys package com.google.android.gms 2>/dev/null | sed -n '/disabledComponents:/,/enabledComponents:/p' | grep -cE '$gmsPattern')"
        else
          echo "GMS_INST=0"
          echo "GMS_RUN=0"
          echo "GMS_DIS=0"
        fi
        echo "LOG_S=$(getprop persist.log.tag.sensors-hal 2>/dev/null)"
        echo "LOG_C=$(getprop persist.log.tag.CwbService 2>/dev/null)"
        echo "LOG_A=$(getprop persist.log.tag.AudioFlinger 2>/dev/null)"
        echo "LOG_A_RT=$(getprop log.tag.AudioFlinger 2>/dev/null)"
        echo "LOG_NFC_RT=$(getprop log.tag.libnfc_nci 2>/dev/null)"
        echo "LOG_L=$(getprop persist.log.tag.light_iface 2>/dev/null)"
        echo "LOG_APM_RT=$(getprop log.tag.APM::HwModule 2>/dev/null)"
        echo "LOG_W=$(getprop persist.log.tag.OplusWifiPowerStatsManager 2>/dev/null)"
        all_sys_pkgs=$(pm list packages -s -u 2>/dev/null)
        enabled_sys_pkgs=$(pm list packages -s -e 2>/dev/null)
        cell_present=0
        cell_disabled=""
        for p in $cellPowerPkgList; do
          if echo "${'$'}all_sys_pkgs" | grep -qx "package:${'$'}p"; then
            cell_present=$((cell_present + 1))
            if ! echo "${'$'}enabled_sys_pkgs" | grep -qx "package:${'$'}p"; then
              cell_disabled="${'$'}{cell_disabled}${'$'}p|"
            fi
          fi
        done
        echo "CELL_PWR_PRESENT=${'$'}cell_present"
        echo "CELL_PWR_DISABLED=${'$'}cell_disabled"
        if pm path com.aiunit.aon >/dev/null 2>&1; then
          echo "AON_MISS=0"
        else
          echo "AON_MISS=1"
        fi
        aon_cfg=$(settings get secure aon_rules_settings 2>/dev/null)
        if echo "${'$'}aon_cfg" | grep -q '"aon_effect_switch":1'; then
          echo "AON_ON=1"
        else
          echo "AON_ON=0"
        fi
        if pm path com.android.providers.calendar >/dev/null 2>&1; then
          echo "CAL_MISS=0"
        else
          echo "CAL_MISS=1"
        fi
        echo "CHARGE_PROT=$(settings get system smart_charge_protection_switch_state 2>/dev/null)"
    """.trimIndent()
    val raw = runRoot(script) ?: return BatterySnapshot(hasRoot = false, hasCellular = hasCellular)
    val values = raw.lineSequence()
        .mapNotNull { line ->
            val idx = line.indexOf('=')
            if (idx > 0) line.substring(0, idx).trim() to line.substring(idx + 1).trim() else null
        }
        .toMap()
    if (values["UID"] != "0") return BatterySnapshot(hasRoot = false, hasCellular = hasCellular)

    val runningGms = values["GMS_RUN"]?.toIntOrNull() ?: 0
    val disabledGms = values["GMS_DIS"]?.toIntOrNull() ?: 0
    val gmsInstalled = values["GMS_INST"] != "0"
    val persistLogsSet = values["LOG_S"] == "W" && values["LOG_C"] == "W" && values["LOG_A"] == "W" && values["LOG_W"] == "W"
    val runtimeLogsOk = values["LOG_A_RT"] == "W" &&
        values["LOG_NFC_RT"] == "W" &&
        values["LOG_L"] == "W" &&
        values["LOG_APM_RT"] == "E"
    val logsReduced = persistLogsSet && runtimeLogsOk
    val logsOverridden = persistLogsSet && !runtimeLogsOk
    val wifiAutoSwitchOff = values["WIFI_AUTO_AP"] != "1" && values["WIFI_AUTO_NET"] != "1"
    val cellPowerPresent = (values["CELL_PWR_PRESENT"]?.toIntOrNull() ?: 0) > 0
    val disabledCellPowerPkgs = if (cellPowerPresent) {
        values["CELL_PWR_DISABLED"]
            .orEmpty()
            .split('|')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    } else {
        emptyList()
    }
    val dozeConst = values["DOZE_CONST"].orEmpty()
    val aodSwitchOn = values["AOD_SWITCH"] == "1"
    val aodImmediateOn = values["AOD_IMMED"] == "1"
    val aonMissing = values["AON_MISS"] == "1"
    val calMissing = values["CAL_MISS"] == "1"

    return BatterySnapshot(
        hasRoot = true,
        adbWifiEnabled = values["ADB_WIFI"] == "1",
        multicastLockCount = values["MCAST"]?.toIntOrNull() ?: 0,
        networkRecDisabled = values["NET_REC"] == "-1",
        wifiScanAlwaysOff = values["WIFI_SCAN"] == "0",
        bleScanAlwaysOff = values["BLE_SCAN"] == "0",
        wifiAutoSwitchOff = wifiAutoSwitchOff,
        freezerEnabled = values["FREEZER"] == "enabled",
        emptyMultiAppCount = values["EMPTY_MA"]?.toIntOrNull() ?: 0,
        staleCompanionDevices = values["STALE_CDM_NAMES"]
            .orEmpty()
            .split('|')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct(),
        staleDozeCount = values["STALE_DOZE"]?.toIntOrNull() ?: 0,
        otaInDozeWhitelist = values["OTA_DOZE"] == "1",
        gmsInstalled = gmsInstalled,
        runningRedundantGmsCount = runningGms,
        redundantGmsDisabled = runningGms == 0 && disabledGms >= 10,
        verboseLogsReduced = logsReduced,
        verboseLogsOverridden = logsOverridden,
        aonPackageMissing = aonMissing,
        residualAonActive = aonMissing && values["AON_ON"] == "1",
        calendarMissingWithChargeProtection = calMissing && values["CHARGE_PROT"] == "1",
        aodAllDayEnabled = aodImmediateOn,
        aodSwitchEnabled = aodSwitchOn,
        hasCellular = hasCellular,
        lightSmart5gEnabled = values["SMART5G"] == "1",
        cellularPowerPkgPresent = cellPowerPresent,
        disabledCellularPowerPkgs = disabledCellPowerPkgs,
        aggressiveDozeEnabled = dozeConst.contains("sensing_to=0") && dozeConst.contains("inactive_to=60000"),
        forcedAppStandbyEnabled = values["FORCED_STANDBY"] == "1",
    )
}

private fun buildScanItems(ctx: Context, s: BatterySnapshot): List<BatteryScanItem> {
    if (!s.hasRoot) {
        return listOf(
            BatteryScanItem(
                id = "no_root",
                title = ctx.getString(R.string.battery_scan_root_title),
                summary = ctx.getString(R.string.battery_scan_root_warn),
                severity = BatteryScanSeverity.WARN,
            ),
        )
    }
    val items = mutableListOf<BatteryScanItem>()
    items += if (!s.adbWifiEnabled && s.multicastLockCount == 0) {
        BatteryScanItem(
            id = "mcast",
            title = ctx.getString(R.string.battery_scan_mcast_title),
            summary = ctx.getString(R.string.battery_scan_mcast_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        BatteryScanItem(
            id = "mcast",
            title = ctx.getString(R.string.battery_scan_mcast_title),
            summary = if (s.adbWifiEnabled) {
                ctx.getString(R.string.battery_scan_mcast_warn_adb)
            } else {
                ctx.getString(R.string.battery_scan_mcast_warn_other, s.multicastLockCount)
            },
            severity = BatteryScanSeverity.WARN,
            quickFix = if (s.adbWifiEnabled) BatteryQuickFix.DISABLE_ADB_WIFI else BatteryQuickFix.NONE,
        )
    }

    items += if (s.networkRecDisabled) {
        BatteryScanItem(
            id = "net_rec",
            title = ctx.getString(R.string.battery_scan_netrec_title),
            summary = ctx.getString(R.string.battery_scan_netrec_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        BatteryScanItem(
            id = "net_rec",
            title = ctx.getString(R.string.battery_scan_netrec_title),
            summary = ctx.getString(R.string.battery_scan_netrec_warn),
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.DISABLE_NET_REC,
        )
    }

    items += if (s.emptyMultiAppCount == 0) {
        BatteryScanItem(
            id = "multiapp",
            title = ctx.getString(R.string.battery_scan_multiapp_title),
            summary = ctx.getString(R.string.battery_scan_multiapp_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        BatteryScanItem(
            id = "multiapp",
            title = ctx.getString(R.string.battery_scan_multiapp_title),
            summary = ctx.getString(R.string.battery_scan_multiapp_warn, s.emptyMultiAppCount),
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.CLEAN_EMPTY_MULTIAPP,
        )
    }

    val scanAndFreezerOk = s.wifiScanAlwaysOff && s.bleScanAlwaysOff && s.freezerEnabled
    items += if (scanAndFreezerOk) {
        BatteryScanItem(
            id = "scan_freezer",
            title = ctx.getString(R.string.battery_scan_bg_title),
            summary = ctx.getString(R.string.battery_scan_bg_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        val reason = when {
            (!s.wifiScanAlwaysOff || !s.bleScanAlwaysOff) && !s.freezerEnabled ->
                ctx.getString(R.string.battery_scan_bg_warn_both)
            !s.wifiScanAlwaysOff || !s.bleScanAlwaysOff ->
                ctx.getString(R.string.battery_scan_bg_warn_scan)
            else -> ctx.getString(R.string.battery_scan_bg_warn_freezer)
        }
        BatteryScanItem(
            id = "scan_freezer",
            title = ctx.getString(R.string.battery_scan_bg_title),
            summary = reason,
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.FIX_SCAN_AND_FREEZER,
        )
    }

    items += if (s.wifiAutoSwitchOff) {
        BatteryScanItem(
            id = "wifi_auto_switch",
            title = ctx.getString(R.string.battery_scan_wifi_switch_title),
            summary = ctx.getString(R.string.battery_scan_wifi_switch_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        BatteryScanItem(
            id = "wifi_auto_switch",
            title = ctx.getString(R.string.battery_scan_wifi_switch_title),
            summary = ctx.getString(R.string.battery_scan_wifi_switch_warn),
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.DISABLE_WIFI_AUTO_SWITCH,
        )
    }

    items += if (s.staleCompanionDevices.isEmpty()) {
        BatteryScanItem(
            id = "stale_companion",
            title = ctx.getString(R.string.battery_scan_companion_title),
            summary = ctx.getString(R.string.battery_scan_companion_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        val deviceNames = s.staleCompanionDevices.joinToString(ctx.getString(R.string.battery_scan_list_sep))
        BatteryScanItem(
            id = "stale_companion",
            title = ctx.getString(R.string.battery_scan_companion_title),
            summary = ctx.getString(R.string.battery_scan_companion_warn, deviceNames),
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.CLEAN_STALE_COMPANION,
        )
    }

    val dozeCleanCount = s.staleDozeCount + if (s.otaInDozeWhitelist) 1 else 0
    items += if (dozeCleanCount == 0) {
        BatteryScanItem(
            id = "doze",
            title = ctx.getString(R.string.battery_scan_doze_title),
            summary = ctx.getString(R.string.battery_scan_doze_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        BatteryScanItem(
            id = "doze",
            title = ctx.getString(R.string.battery_scan_doze_title),
            summary = ctx.getString(R.string.battery_scan_doze_warn, dozeCleanCount),
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.CLEAN_STALE_DOZE,
        )
    }

    if (s.gmsInstalled) {
        items += if (s.runningRedundantGmsCount == 0) {
            BatteryScanItem(
                id = "gms_services",
                title = ctx.getString(R.string.battery_scan_gms_title),
                summary = ctx.getString(R.string.battery_scan_gms_ok),
                severity = BatteryScanSeverity.PASS,
            )
        } else {
            BatteryScanItem(
                id = "gms_services",
                title = ctx.getString(R.string.battery_scan_gms_title),
                summary = ctx.getString(R.string.battery_scan_gms_warn, s.runningRedundantGmsCount),
                severity = BatteryScanSeverity.WARN,
                quickFix = BatteryQuickFix.DISABLE_REDUNDANT_GMS,
            )
        }
    }

    items += if (s.verboseLogsReduced) {
        BatteryScanItem(
            id = "verbose_logs",
            title = ctx.getString(R.string.battery_scan_logs_title),
            summary = ctx.getString(R.string.battery_scan_logs_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        BatteryScanItem(
            id = "verbose_logs",
            title = ctx.getString(R.string.battery_scan_logs_title),
            summary = if (s.verboseLogsOverridden) {
                ctx.getString(R.string.battery_scan_logs_warn_overridden)
            } else {
                ctx.getString(R.string.battery_scan_logs_warn)
            },
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.REDUCE_VERBOSE_LOGS,
        )
    }

    if (s.cellularPowerPkgPresent) {
        items += if (s.disabledCellularPowerPkgs.isEmpty()) {
            BatteryScanItem(
                id = "cellular_power_pkgs",
                title = ctx.getString(R.string.battery_scan_cell_power_title),
                summary = ctx.getString(
                    if (s.hasCellular) {
                        R.string.battery_scan_cell_power_ok
                    } else {
                        R.string.battery_scan_cell_power_ok_wifi
                    },
                ),
                severity = BatteryScanSeverity.PASS,
            )
        } else {
            val shortList = s.disabledCellularPowerPkgs.map { compactPowerDepName(it) }
            val sep = ctx.getString(R.string.battery_scan_list_sep)
            val displayNames = if (shortList.size <= 3) {
                shortList.joinToString(sep)
            } else {
                ctx.getString(
                    R.string.battery_scan_list_more,
                    shortList.take(3).joinToString(sep),
                    shortList.size,
                )
            }
            BatteryScanItem(
                id = "cellular_power_pkgs",
                title = ctx.getString(R.string.battery_scan_cell_power_title),
                summary = ctx.getString(
                    if (s.hasCellular) {
                        R.string.battery_scan_cell_power_warn
                    } else {
                        R.string.battery_scan_cell_power_warn_wifi
                    },
                    displayNames,
                ),
                severity = BatteryScanSeverity.WARN,
                quickFix = BatteryQuickFix.ENABLE_CELLULAR_POWER_PKGS,
            )
        }
    }

    if (s.residualAonActive) {
        items += BatteryScanItem(
            id = "residual_aon",
            title = ctx.getString(R.string.battery_scan_aon_title),
            summary = ctx.getString(R.string.battery_scan_aon_warn),
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.DISABLE_RESIDUAL_AON,
        )
    }

    if (s.calendarMissingWithChargeProtection) {
        items += BatteryScanItem(
            id = "charge_prot_cal",
            title = ctx.getString(R.string.battery_scan_charge_prot_title),
            summary = ctx.getString(R.string.battery_scan_charge_prot_warn),
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.DISABLE_SMART_CHARGE_PROTECTION,
        )
    }
    return items
}

private fun setBatteryPersistFlag(ctx: Context, key: String, value: Boolean) {
    ctx.settingsPrefs().edit().putBoolean(key, value).apply()
}

private fun applyAdbWifiDisabled(): Boolean =
    runRoot("settings put global adb_wifi_enabled 0") != null

private fun applyNetworkRecDisabled(ctx: Context, enabled: Boolean): Boolean {
    val ok = runRoot("settings put global network_recommendations_enabled ${if (enabled) -1 else 0}") != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_NET_REC, enabled)
    return ok
}

private fun applyScanAlwaysDisabled(ctx: Context, enabled: Boolean): Boolean {
    val v = if (enabled) 0 else 1
    val ok = runRoot("settings put global wifi_scan_always_enabled $v; settings put global ble_scan_always_enabled $v") != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_SCAN_OFF, enabled)
    return ok
}

private fun applyWifiAutoSwitchDisabled(ctx: Context, disabled: Boolean): Boolean {
    val v = if (disabled) 0 else 1
    val ok = runRoot(
        "settings put global wifi_auto_change_access_point $v; " +
            "settings put global wifi_auto_change_network $v",
    ) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_WIFI_AUTO_SWITCH_OFF, disabled)
    return ok
}

private fun cleanStaleCompanionAssociations(): Boolean =
    runRoot(
        """
        bt_bonded=$(dumpsys bluetooth_manager 2>/dev/null | sed -n '/Bonded devices:/,/Other devices:/p')
        cdm_dump=$(dumpsys companiondevice 2>/dev/null)
        cdm_present=$(echo "${'$'}cdm_dump" | sed -n '/Companion Device Present:/,/Companion Device Application Controller:/p')
        cdm_list=$(cmd companiondevice list 0 2>/dev/null)
        [ -z "${'$'}cdm_list" ] && cdm_list=$(echo "${'$'}cdm_dump" | sed -n '/Companion Device Associations:/,/Last Removed Association:/p')
        echo "${'$'}cdm_list" | grep 'Association{' | while IFS= read -r line; do
          echo "${'$'}line" | grep -q 'mNotifyOnDeviceNearby=true' || continue
          echo "${'$'}line" | grep -q 'mRevoked=true' && continue
          id=$(echo "${'$'}line" | sed -n 's/.*mId=\([0-9]*\).*/\1/p')
          pkg=$(echo "${'$'}line" | sed -n "s/.*mPackageName='\([^']*\)'.*/\1/p")
          mac=$(echo "${'$'}line" | sed -n 's/.*mDeviceMacAddress=\([0-9a-fA-F:]*\).*/\1/p')
          [ -z "${'$'}pkg" ] && continue
          remove=0
          if ! pm path "${'$'}pkg" >/dev/null 2>&1; then
            remove=1
          elif echo "${'$'}line" | grep -q 'mLastTimeConnectedMs=None'; then
            connected=0
            if [ -n "${'$'}mac" ]; then
              mac_tail=$(echo "${'$'}mac" | awk -F: '{print toupper(${'$'}(NF-1)":"${'$'}NF)}')
              echo "${'$'}cdm_present" | grep -qi "${'$'}mac" && connected=1
              echo "${'$'}bt_bonded" | grep -i "${'$'}mac_tail" | grep -qE 'ACL BR/EDR:Y|LE:Y' && connected=1
            fi
            [ "${'$'}connected" = "0" ] && remove=1
          fi
          if [ "${'$'}remove" = "1" ]; then
            done_flag=0
            if [ -n "${'$'}mac" ]; then
              cmd companiondevice disassociate 0 "${'$'}pkg" "${'$'}mac" >/dev/null 2>&1 && done_flag=1
              [ "${'$'}done_flag" = "0" ] && cmd companiondevice disassociate 0 "${'$'}pkg" --mac-address "${'$'}mac" >/dev/null 2>&1 && done_flag=1
            fi
            if [ "${'$'}done_flag" = "0" ] && [ -n "${'$'}id" ]; then
              cmd companiondevice disassociate 0 "${'$'}pkg" --id "${'$'}id" >/dev/null 2>&1 || true
            fi
          fi
        done
        """.trimIndent(),
    ) != null

private fun compactPowerDepName(pkg: String): String =
    pkg.removePrefix("com.oplus.")
        .removePrefix("com.mediatek.")
        .removePrefix("vendor.mediatek.")
        .removePrefix("com.android.")

private fun enableCellularPowerPackages(pkgs: List<String>): Boolean {
    if (pkgs.isEmpty()) return true
    val cmd = pkgs.joinToString("; ") { p ->
        val overlayCmd = if (p in NETWORK_POWER_OVERLAY_PACKAGES) {
            "; cmd overlay enable '$p' 2>/dev/null || true"
        } else {
            ""
        }
        "cmd package install-existing --user 0 '$p' 2>/dev/null || pm install-existing '$p' 2>/dev/null || true; " +
            "pm enable '$p' 2>/dev/null || true$overlayCmd"
    }
    return runRoot(cmd) != null
}

private fun applyFreezerEnabled(ctx: Context, enabled: Boolean): Boolean {
    val ok = runRoot(
        if (enabled) {
            "settings put global cached_apps_freezer enabled; settings put global settings_enable_monitor_phantom_procs false"
        } else {
            "settings put global cached_apps_freezer default; settings put global settings_enable_monitor_phantom_procs true"
        },
    ) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_FREEZER, enabled)
    return ok
}

private fun buildRedundantGmsCommand(disabled: Boolean): String {
    val action = if (disabled) "disable" else "enable"
    return GMS_REDUNDANT_SERVICES.joinToString("; ") { "pm $action '$it' 2>/dev/null || true" }
}

private fun applyRedundantGmsDisabled(ctx: Context, disabled: Boolean): Boolean {
    val ok = runRoot(buildRedundantGmsCommand(disabled)) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_REDUNDANT_GMS, disabled)
    return ok
}

private fun buildVerboseLogsCommand(reduced: Boolean): String {
    val infoLevel = if (reduced) "W" else "I"
    val warnLevel = if (reduced) "E" else "W"
    val infoCmd = VERBOSE_LOG_TAGS.joinToString("; ") { tag ->
        "setprop 'persist.log.tag.$tag' $infoLevel; setprop 'log.tag.$tag' $infoLevel"
    }
    val warnCmd = VERBOSE_WARN_LOG_TAGS.joinToString("; ") { tag ->
        "setprop 'persist.log.tag.$tag' $warnLevel; setprop 'log.tag.$tag' $warnLevel"
    }
    return "$infoCmd; $warnCmd"
}

private fun applyVerboseLogsReduced(ctx: Context, reduced: Boolean): Boolean {
    val ok = runRoot(buildVerboseLogsCommand(reduced)) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_VERBOSE_LOGS, reduced)
    return ok
}

private fun applyAodAvoidAllDay(ctx: Context, enableOpt: Boolean): Boolean {
    val prefs = ctx.settingsPrefs()
    return if (enableOpt) {
        val raw = runRoot(
            """
            echo "IMMED=$(settings get secure Setting_AodEnableImmediate 2>/dev/null)"
            echo "ES=$(settings get secure Setting_AodUserEnergySavingSet 2>/dev/null)"
            echo "TIME=$(settings get secure Setting_AodUserSetTime 2>/dev/null)"
            echo "PANO=$(settings get secure oplus_keyguard_panoramic_aod_support 2>/dev/null)"
            """.trimIndent(),
        ) ?: return false
        val map = raw.lineSequence()
            .mapNotNull { line ->
                val i = line.indexOf('=')
                if (i > 0) line.substring(0, i).trim() to line.substring(i + 1).trim() else null
            }
            .toMap()
        val curImmed = map["IMMED"]?.toIntOrNull() ?: 1
        val curEs = map["ES"]?.toIntOrNull() ?: 0
        val curTime = map["TIME"]?.toIntOrNull() ?: 0
        val panoSupport = map["PANO"] == "1"
        if (curImmed == 1) {
            prefs.edit()
                .putInt(PREF_SAVED_AOD_IMMEDIATE, curImmed)
                .putInt(PREF_SAVED_AOD_ENERGY_SAVING, curEs)
                .putInt(PREF_SAVED_AOD_USER_SET_TIME, curTime)
                .apply()
        }
        // 仅关闭全天显示（Setting_AodEnableImmediate=0），不修改 Setting_AodState，完整保留全景息屏样式与独立点击亮屏设置。
        val targetEs = if (curEs > 0) curEs else if (panoSupport) 2 else 1
        val setEsCmd = if (curTime == 1) "" else "; settings put secure Setting_AodUserEnergySavingSet $targetEs"
        val ok = runRoot("settings put secure Setting_AodEnableImmediate 0$setEsCmd") != null
        if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_AOD_NO_ALLDAY, true)
        ok
    } else {
        val savedImmed = prefs.getInt(PREF_SAVED_AOD_IMMEDIATE, 1)
        val savedEs = prefs.getInt(PREF_SAVED_AOD_ENERGY_SAVING, 0)
        val savedTime = prefs.getInt(PREF_SAVED_AOD_USER_SET_TIME, 0)
        val ok = runRoot(
            "settings put secure Setting_AodEnableImmediate $savedImmed; " +
                "settings put secure Setting_AodUserEnergySavingSet $savedEs; " +
                "settings put secure Setting_AodUserSetTime $savedTime",
        ) != null
        if (ok) {
            prefs.edit()
                .remove(PREF_SAVED_AOD_IMMEDIATE)
                .remove(PREF_SAVED_AOD_ENERGY_SAVING)
                .remove(PREF_SAVED_AOD_USER_SET_TIME)
                .putBoolean(PREF_PERSIST_AOD_NO_ALLDAY, false)
                .apply()
        }
        ok
    }
}

private fun applyResidualAonDisabled(ctx: Context, disable: Boolean): Boolean {
    val ok = runRoot(
        if (disable) {
            "settings put secure aon_rules_settings '$AON_DISABLED_JSON'"
        } else {
            "settings delete secure aon_rules_settings"
        },
    ) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_RESIDUAL_AON, disable)
    return ok
}

private fun applySmartChargeProtectionDisabled(): Boolean =
    runRoot("settings put system smart_charge_protection_switch_state 0") != null

private fun applyLightSmart5g(ctx: Context, enabled: Boolean): Boolean {
    val ok = runRoot("settings put system oplus.radio.light_smart5g_switch ${if (enabled) 1 else 0}") != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_SMART_5G, enabled)
    return ok
}

private fun cleanEmptyMultiAppUsers(): Boolean =
    runRoot(
        """
        for u in 995 996 997 998 999; do
          if pm list users 2>/dev/null | grep -q "UserInfo{${'$'}u:" && [ -z "$(pm list packages -3 --user "${'$'}u" 2>/dev/null)" ]; then
            pm remove-user "${'$'}u" 2>/dev/null || {
              pm uninstall --user "${'$'}u" com.google.android.gms 2>/dev/null || true
              pm uninstall --user "${'$'}u" com.google.android.gsf 2>/dev/null || true
              pm uninstall --user "${'$'}u" com.android.healthconnect.controller 2>/dev/null || true
            }
          fi
        done
        """.trimIndent(),
    ) != null

private const val CLEAN_STALE_DOZE_CMD =
    "for p in \$(dumpsys deviceidle 2>/dev/null | sed -n '/Whitelist user apps:/,/Whitelist (except idle)/p' | grep '^    ' | tr -d ' '); do " +
        "pm path \"\$p\" >/dev/null 2>&1 || dumpsys deviceidle whitelist \"-\$p\" 2>/dev/null || true; " +
        "done; dumpsys deviceidle whitelist -com.oplus.ota 2>/dev/null || true"

private fun cleanStaleDozeWhitelist(ctx: Context): Boolean {
    val ok = runRoot(CLEAN_STALE_DOZE_CMD) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_CLEAN_STALE_DOZE, true)
    return ok
}

private fun applyAggressiveDoze(ctx: Context, enabled: Boolean): Boolean {
    val ok = runRoot(
        if (enabled) {
            "settings put global device_idle_constants '$AGGRESSIVE_DOZE_CONSTANTS'"
        } else {
            "settings delete global device_idle_constants"
        },
    ) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_AGGRESSIVE_DOZE, enabled)
    return ok
}

private fun applyForcedAppStandby(ctx: Context, enabled: Boolean): Boolean {
    val v = if (enabled) 1 else 0
    val ok = runRoot(
        "settings put global forced_app_standby_enabled $v; " +
            "settings put global forced_app_standby_for_small_battery_enabled $v",
    ) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_FORCED_STANDBY, enabled)
    return ok
}

internal fun buildPersistedBatteryShell(ctx: Context, delayedOnly: Boolean = false): String {
    val prefs = ctx.settingsPrefs()
    val cmds = mutableListOf<String>()
    if (!delayedOnly) {
        if (prefs.getBoolean(PREF_PERSIST_NET_REC, false)) {
            cmds += "settings put global network_recommendations_enabled -1"
        }
        if (prefs.getBoolean(PREF_PERSIST_SCAN_OFF, false)) {
            cmds += "settings put global wifi_scan_always_enabled 0; settings put global ble_scan_always_enabled 0"
        }
        if (prefs.getBoolean(PREF_PERSIST_WIFI_AUTO_SWITCH_OFF, false)) {
            cmds += "settings put global wifi_auto_change_access_point 0; settings put global wifi_auto_change_network 0"
        }
        if (prefs.getBoolean(PREF_PERSIST_FREEZER, false)) {
            cmds += "settings put global cached_apps_freezer enabled; settings put global settings_enable_monitor_phantom_procs false"
        }
        if (prefs.getBoolean(PREF_PERSIST_AOD_NO_ALLDAY, false)) {
            cmds += "settings put secure Setting_AodEnableImmediate 0"
        }
        if (prefs.getBoolean(PREF_PERSIST_RESIDUAL_AON, false)) {
            cmds += "settings put secure aon_rules_settings '$AON_DISABLED_JSON'"
        }
        if (prefs.getBoolean(PREF_PERSIST_SMART_5G, false)) {
            cmds += "settings put system oplus.radio.light_smart5g_switch 1"
        }
        if (prefs.getBoolean(PREF_PERSIST_AGGRESSIVE_DOZE, false)) {
            cmds += "settings put global device_idle_constants '$AGGRESSIVE_DOZE_CONSTANTS'"
        }
        if (prefs.getBoolean(PREF_PERSIST_FORCED_STANDBY, false)) {
            cmds += "settings put global forced_app_standby_enabled 1; settings put global forced_app_standby_for_small_battery_enabled 1"
        }
    }
    if (prefs.getBoolean(PREF_PERSIST_VERBOSE_LOGS, false)) {
        cmds += buildVerboseLogsCommand(true)
    }
    if (prefs.getBoolean(PREF_PERSIST_REDUNDANT_GMS, false)) {
        cmds += buildRedundantGmsCommand(true)
    }
    if (prefs.getBoolean(PREF_PERSIST_CLEAN_STALE_DOZE, false)) {
        cmds += CLEAN_STALE_DOZE_CMD
    }
    return cmds.joinToString("; ")
}

@Composable
internal fun BatteryOptimizationScreen(
    onBack: () -> Unit,
    showBack: Boolean = true,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val listScroll = rememberSettingsListScroll(listState)
    var snapshot by remember { mutableStateOf<BatterySnapshot?>(null) }
    var scanning by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    fun rescan() {
        scope.launch {
            scanning = true
            snapshot = null
            val result = withContext(Dispatchers.IO) { scanBatterySnapshot(ctx) }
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
            snapshot = withContext(Dispatchers.IO) { scanBatterySnapshot(ctx) }
            busy = false
        }
    }

    LaunchedEffect(Unit) { rescan() }

    val current = snapshot
    val scanItems = remember(current) { current?.let { buildScanItems(ctx, it) }.orEmpty() }
    val warnCount = scanItems.count { it.severity == BatteryScanSeverity.WARN }

    Scaffold(
        topBar = {
            SettingsTopAppBar(
                title = stringResource(R.string.battery_opt_title),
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
                    scanning && current == null -> stringResource(R.string.battery_opt_group_scan_running)
                    current == null || !current.hasRoot -> stringResource(R.string.battery_opt_group_scan)
                    warnCount == 0 -> stringResource(R.string.battery_opt_group_scan_all_ok)
                    else -> stringResource(R.string.battery_opt_group_scan_warns, warnCount)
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
                            title = stringResource(R.string.battery_opt_scanning_title),
                            summary = stringResource(R.string.battery_opt_scanning_summary),
                            severity = BatteryScanSeverity.NEUTRAL,
                            actionLabel = null,
                            enabled = false,
                            onClick = null,
                        )
                    } else {
                        scanItems.forEachIndexed { index, item ->
                            if (index > 0) SettingsItemDivider(startInset = SETTINGS_CATEGORY_TEXT_START)
                            val clickable = item.quickFix != BatteryQuickFix.NONE && !busy
                            val actionText = when (item.quickFix) {
                                BatteryQuickFix.NONE -> null
                                BatteryQuickFix.DISABLE_ADB_WIFI -> stringResource(R.string.battery_scan_close_action)
                                BatteryQuickFix.CLEAN_STALE_COMPANION -> stringResource(R.string.battery_scan_unbind_action)
                                BatteryQuickFix.ENABLE_CELLULAR_POWER_PKGS -> stringResource(R.string.battery_scan_enable_action)
                                else -> stringResource(R.string.battery_scan_fix_action)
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
                                            BatteryQuickFix.DISABLE_ADB_WIFI -> runAction { applyAdbWifiDisabled() }
                                            BatteryQuickFix.DISABLE_NET_REC -> runAction { applyNetworkRecDisabled(ctx, true) }
                                            BatteryQuickFix.CLEAN_EMPTY_MULTIAPP -> runAction { cleanEmptyMultiAppUsers() }
                                            BatteryQuickFix.FIX_SCAN_AND_FREEZER -> runAction {
                                                applyScanAlwaysDisabled(ctx, true) && applyFreezerEnabled(ctx, true)
                                            }
                                            BatteryQuickFix.DISABLE_WIFI_AUTO_SWITCH -> runAction {
                                                applyWifiAutoSwitchDisabled(ctx, true)
                                            }
                                            BatteryQuickFix.CLEAN_STALE_COMPANION -> runAction {
                                                cleanStaleCompanionAssociations()
                                            }
                                            BatteryQuickFix.CLEAN_STALE_DOZE -> runAction { cleanStaleDozeWhitelist(ctx) }
                                            BatteryQuickFix.DISABLE_REDUNDANT_GMS -> runAction { applyRedundantGmsDisabled(ctx, true) }
                                            BatteryQuickFix.REDUCE_VERBOSE_LOGS -> runAction { applyVerboseLogsReduced(ctx, true) }
                                            BatteryQuickFix.ENABLE_CELLULAR_POWER_PKGS -> runAction {
                                                enableCellularPowerPackages(current.disabledCellularPowerPkgs)
                                            }
                                            BatteryQuickFix.DISABLE_RESIDUAL_AON -> runAction { applyResidualAonDisabled(ctx, true) }
                                            BatteryQuickFix.DISABLE_SMART_CHARGE_PROTECTION -> runAction {
                                                applySmartChargeProtectionDisabled()
                                            }
                                            BatteryQuickFix.NONE -> Unit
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

            item { SettingsSmallTitle(text = stringResource(R.string.battery_opt_group_switches)) }

            item {
                val enabled = current?.hasRoot == true && !busy
                SettingsCard {
                    SettingsSwitchPreference(
                        checked = current?.networkRecDisabled == true,
                        onCheckedChange = { target -> runAction { applyNetworkRecDisabled(ctx, target) } },
                        title = stringResource(R.string.battery_sw_netrec_title),
                        developerConfirmedSubtitle = stringResource(R.string.battery_sw_netrec_sub),
                        enabled = enabled,
                    )
                    SettingsItemDivider()
                    SettingsSwitchPreference(
                        checked = current?.let { it.wifiScanAlwaysOff && it.bleScanAlwaysOff } == true,
                        onCheckedChange = { target -> runAction { applyScanAlwaysDisabled(ctx, target) } },
                        title = stringResource(R.string.battery_sw_scan_title),
                        enabled = enabled,
                    )
                    SettingsItemDivider()
                    SettingsSwitchPreference(
                        checked = current?.wifiAutoSwitchOff == true,
                        onCheckedChange = { target -> runAction { applyWifiAutoSwitchDisabled(ctx, target) } },
                        title = stringResource(R.string.battery_sw_wifi_switch_title),
                        enabled = enabled,
                    )
                    SettingsItemDivider()
                    SettingsSwitchPreference(
                        checked = current?.freezerEnabled == true,
                        onCheckedChange = { target -> runAction { applyFreezerEnabled(ctx, target) } },
                        title = stringResource(R.string.battery_sw_freezer_title),
                        enabled = enabled,
                    )
                    if (current?.gmsInstalled != false) {
                        SettingsItemDivider()
                        SettingsSwitchPreference(
                            checked = current?.redundantGmsDisabled == true,
                            onCheckedChange = { target -> runAction { applyRedundantGmsDisabled(ctx, target) } },
                            title = stringResource(R.string.battery_sw_gms_title),
                            enabled = enabled,
                        )
                    }
                    SettingsItemDivider()
                    SettingsSwitchPreference(
                        checked = current?.verboseLogsReduced == true,
                        onCheckedChange = { target -> runAction { applyVerboseLogsReduced(ctx, target) } },
                        title = stringResource(R.string.battery_sw_logs_title),
                        enabled = enabled,
                    )
                    if (current?.aodSwitchEnabled == true) {
                        SettingsItemDivider()
                        SettingsSwitchPreference(
                            checked = !current.aodAllDayEnabled,
                            onCheckedChange = { target -> runAction { applyAodAvoidAllDay(ctx, target) } },
                            title = stringResource(R.string.battery_sw_aod_title),
                            enabled = enabled,
                        )
                    }
                    if (current?.aonPackageMissing == true) {
                        SettingsItemDivider()
                        SettingsSwitchPreference(
                            checked = !current.residualAonActive,
                            onCheckedChange = { target -> runAction { applyResidualAonDisabled(ctx, target) } },
                            title = stringResource(R.string.battery_sw_aon_title),
                            enabled = enabled,
                        )
                    }
                    if (current?.hasCellular == true) {
                        SettingsItemDivider()
                        SettingsSwitchPreference(
                            checked = current.lightSmart5gEnabled,
                            onCheckedChange = { target -> runAction { applyLightSmart5g(ctx, target) } },
                            title = stringResource(R.string.battery_sw_smart5g_title),
                            enabled = enabled,
                        )
                    }
                }
            }

            item { SettingsSmallTitle(text = stringResource(R.string.battery_opt_group_aggressive)) }

            item {
                val enabled = current?.hasRoot == true && !busy
                SettingsCard {
                    SettingsSwitchPreference(
                        checked = current?.aggressiveDozeEnabled == true,
                        onCheckedChange = { target -> runAction { applyAggressiveDoze(ctx, target) } },
                        title = stringResource(R.string.battery_agg_deep_doze_title),
                        developerConfirmedSubtitle = stringResource(R.string.battery_agg_deep_doze_sub),
                        enabled = enabled,
                    )
                    SettingsItemDivider()
                    SettingsSwitchPreference(
                        checked = current?.forcedAppStandbyEnabled == true,
                        onCheckedChange = { target -> runAction { applyForcedAppStandby(ctx, target) } },
                        title = stringResource(R.string.battery_agg_standby_title),
                        developerConfirmedSubtitle = stringResource(R.string.battery_agg_standby_sub),
                        enabled = enabled,
                    )
                }
            }

            item { Box(Modifier.height(24.dp)) }
        }
    }
}

@Composable
internal fun ScanGroupHeader(
    title: String,
    showRescan: Boolean,
    onRescan: () -> Unit,
) {
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            SettingsSmallTitle(text = title)
            if (showRescan) {
                Text(
                    text = stringResource(R.string.battery_opt_rescan),
                    style = COUITheme.textStyles.subtitle.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = COUITheme.colorScheme.primary,
                    modifier = Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onRescan,
                        )
                        .padding(horizontal = SETTINGS_GROUP_TITLE_START, vertical = 10.dp),
                )
            }
        },
    ) { children, constraints ->
        val rescan = children.getOrNull(1)?.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val titleWidth = (constraints.maxWidth - (rescan?.width ?: 0)).coerceAtLeast(0)
        val header = children[0].measure(constraints.copy(minWidth = titleWidth, maxWidth = titleWidth))
        layout(constraints.maxWidth, header.height) {
            header.placeRelative(0, 0)
            rescan?.placeRelative(constraints.maxWidth - rescan.width, (header.height - rescan.height) / 2)
        }
    }
}

@Composable
internal fun BatteryScanRow(
    title: String,
    summary: String?,
    severity: BatteryScanSeverity,
    actionLabel: String?,
    enabled: Boolean,
    onClick: (() -> Unit)?,
) {
    val icon = when (severity) {
        BatteryScanSeverity.PASS -> ScanPassCircleIcon
        BatteryScanSeverity.WARN -> ScanWarnCircleIcon
        BatteryScanSeverity.NEUTRAL -> ScanNeutralCircleIcon
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null && enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(22.dp),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
        ) {
            Text(
                text = title,
                style = COUITheme.textStyles.body1,
                color = COUITheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    style = COUITheme.textStyles.body2,
                    color = settingsSummaryTextColor(),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (actionLabel != null) {
            Text(
                text = actionLabel,
                style = COUITheme.textStyles.body2.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = COUITheme.colorScheme.primary,
                maxLines = 1,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}
