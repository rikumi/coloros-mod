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
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val BATTERY_OPT_PAGE = "battery_optimization"

private const val PREF_PERSIST_NET_REC = "battery_opt_persist_netrec"
private const val PREF_PERSIST_SCAN_OFF = "battery_opt_persist_scan_off"
private const val PREF_PERSIST_WIFI_AUTO_SWITCH_OFF = "battery_opt_persist_wifi_auto_switch_off"
private const val PREF_PERSIST_FREEZER = "battery_opt_persist_freezer"
private const val PREF_PERSIST_REDUNDANT_GMS = "battery_opt_persist_redundant_gms"
private const val PREF_PERSIST_VERBOSE_LOGS = "battery_opt_persist_verbose_logs"
private const val PREF_PERSIST_AOD_NO_ALLDAY = "battery_opt_persist_aod_no_allday"
private const val PREF_PERSIST_RESIDUAL_AON = "battery_opt_persist_residual_aon"
private const val PREF_PERSIST_SMART_5G = "battery_opt_persist_smart5g"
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
private val SCAN_HIGH_RED = Color(0xFFEF4444)

private const val SCREEN_OFF_MIN_DURATION_MS = 60_000L
private const val SCREEN_OFF_NOMINAL_VOLTAGE_V = 3.85
// Equivalent to ~5 mAh/min and ~10 mAh/min at nominal single-cell voltage (~4.0V).
private const val SCREEN_OFF_LOW_POWER_W = 1.2
private const val SCREEN_OFF_MODERATE_POWER_W = 2.4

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

internal enum class BatteryScanSeverity { PASS, MODERATE, WARN, HIGH, NEUTRAL }

private data class LastScreenOffStats(
    val durationMs: Long,
    val drainMah: Double,
    val avgWatts: Double,
)

private enum class BatteryQuickFix {
    NONE,
    DISABLE_ADB_WIFI,
    ENABLE_ADB_WIFI_AUTO_OFF,
    FIX_GMS_ISSUES,
    FIX_WIFI_BT_SCAN,
    REDUCE_VERBOSE_LOGS,
    ENABLE_BATTERY_PKG,
    FIX_CELLULAR_POWER,
    FIX_AOD_TAP_TO_SHOW,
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
    val lastScreenOff: LastScreenOffStats? = null,
    val adbWifiEnabled: Boolean = false,
    val adbWifiAutoOffEnabled: Boolean = false,
    val multicastLockCount: Int = 0,
    val networkRecDisabled: Boolean = false,
    val wifiScanAlwaysOff: Boolean = false,
    val bleScanAlwaysOff: Boolean = false,
    val wifiAutoSwitchOff: Boolean = false,
    val freezerEnabled: Boolean = false,
    val emptyMultiAppCount: Int = 0,
    val staleCompanionDevices: List<String> = emptyList(),
    val gmsInstalled: Boolean = true,
    val runningRedundantGmsCount: Int = 0,
    val verboseLogsReduced: Boolean = false,
    val verboseLogsOverridden: Boolean = false,
    val residualAonActive: Boolean = false,
    val calendarMissingWithChargeProtection: Boolean = false,
    val aodAllDayEnabled: Boolean = false,
    val aodSwitchEnabled: Boolean = false,
    val hasCellular: Boolean = false,
    val batteryPkgPresent: Boolean = false,
    val batteryPkgDisabled: Boolean = false,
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

internal val ScanModerateCircleIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ScanModerateCircleIcon",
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
        path(fill = SolidColor(Color.White)) {
            moveTo(12f, 6.4f)
            arcToRelative(1.25f, 1.25f, 0f, true, false, 0f, 2.5f)
            arcToRelative(1.25f, 1.25f, 0f, true, false, 0f, -2.5f)
            close()
        }
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
        ) {
            moveTo(12f, 11.2f)
            verticalLineTo(17.0f)
        }
    }.build()
}

internal val ScanHighCircleIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ScanHighCircleIcon",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(SCAN_HIGH_RED), pathFillType = PathFillType.NonZero) {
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

private val HIST_DAYS_RE = Regex("(\\d+)d")
private val HIST_HOURS_RE = Regex("(\\d+)h")
private val HIST_MINS_RE = Regex("(\\d+)m(?!s)")
private val HIST_SECS_RE = Regex("(\\d+)s")
private val HIST_MS_RE = Regex("(\\d+)ms")
private val HIST_LEVEL_RE = Regex("^\\d{1,3}$")
private val HIST_F2_DATE_RE = Regex("^(\\d{2})-(\\d{2})$")
private val HIST_F2_TIME_RE = Regex("^(\\d{2}):(\\d{2}):(\\d{2})\\.(\\d{3})$")
private val HIST_RESET_YEAR_RE = Regex("RESET:TIME:\\s*(\\d{4})-(\\d{2})-(\\d{2})")

private fun parseBatteryHistoryTimeMs(token: String): Long? {
    if (token == "0") return 0L
    if (!token.startsWith("+")) return null
    val body = token.substring(1)
    var total = 0L
    var matched = false
    HIST_DAYS_RE.find(body)?.groupValues?.get(1)?.toLongOrNull()?.let {
        total += it * 86_400_000L
        matched = true
    }
    HIST_HOURS_RE.find(body)?.groupValues?.get(1)?.toLongOrNull()?.let {
        total += it * 3_600_000L
        matched = true
    }
    HIST_MINS_RE.find(body)?.groupValues?.get(1)?.toLongOrNull()?.let {
        total += it * 60_000L
        matched = true
    }
    HIST_SECS_RE.find(body)?.groupValues?.get(1)?.toLongOrNull()?.let {
        total += it * 1_000L
        matched = true
    }
    HIST_MS_RE.find(body)?.groupValues?.get(1)?.toLongOrNull()?.let {
        total += it
        matched = true
    }
    return if (matched) total else null
}

private fun parseFormat2WallTimeMs(
    dateToken: String,
    timeToken: String,
    year: Int,
): Pair<Int, Long>? {
    val dm = HIST_F2_DATE_RE.matchEntire(dateToken) ?: return null
    val tm = HIST_F2_TIME_RE.matchEntire(timeToken) ?: return null
    val month = dm.groupValues[1].toIntOrNull() ?: return null
    val day = dm.groupValues[2].toIntOrNull() ?: return null
    val hour = tm.groupValues[1].toIntOrNull() ?: return null
    val minute = tm.groupValues[2].toIntOrNull() ?: return null
    val second = tm.groupValues[3].toIntOrNull() ?: return null
    val millis = tm.groupValues[4].toIntOrNull() ?: return null
    val cal = java.util.Calendar.getInstance().apply {
        clear()
        set(year, month - 1, day, hour, minute, second)
        set(java.util.Calendar.MILLISECOND, millis)
    }
    return month to cal.timeInMillis
}

private fun normalizeSingleCellVoltageV(voltMv: Int): Double? = when {
    voltMv in 2500..4700 -> voltMv / 1000.0
    voltMv in 5000..9400 -> voltMv / 2000.0
    else -> null
}

private fun formatPowerWatts(watts: Double): String {
    val safe = watts.coerceAtLeast(0.0)
    val rounded = kotlin.math.round(safe * 100.0) / 100.0
    val formatted = String.format(java.util.Locale.US, "%.2f", rounded)
    return formatted.trimEnd('0').trimEnd('.')
}

private fun parseLastScreenOffStats(
    histLines: List<String>,
    batteryCapacityMah: Double,
): LastScreenOffStats? {
    var lastValid: LastScreenOffStats? = null
    var curYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
    var lastF2Month = -1
    var curMs = -1L
    var curChargeMah = -1
    var curVoltMv = -1
    var curLevel = -1
    var plugged = false
    var charging = false
    var screenOn: Boolean? = null
    var awaitingInitialStateAfterReset = false

    var offStartMs = -1L
    var offStartChargeMah = -1
    var offStartChargeSettled = false
    var offStartVoltMv = -1
    var offStartVoltSettled = false
    var offStartLevel = -1
    var offHadCharging = false

    for (rawLine in histLines) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        if (line.contains("RESET:TIME:") || line.contains(" SHUTDOWN") || line.contains(" START")) {
            HIST_RESET_YEAR_RE.find(line)?.let { m ->
                m.groupValues[1].toIntOrNull()?.let { curYear = it }
                m.groupValues[2].toIntOrNull()?.let { lastF2Month = it }
            }
            curMs = -1L
            curChargeMah = -1
            curVoltMv = -1
            curLevel = -1
            plugged = false
            charging = false
            screenOn = null
            awaitingInitialStateAfterReset = line.contains("RESET:TIME:")
            offStartMs = -1L
            offStartChargeMah = -1
            offStartChargeSettled = false
            offStartVoltMv = -1
            offStartVoltSettled = false
            offStartLevel = -1
            offHadCharging = false
            continue
        }
        val tokens = line.split(Regex("\\s+"))
        if (tokens.size < 3) continue

        val timeMs: Long
        var startIdx: Int
        val f2Parsed = parseFormat2WallTimeMs(tokens[0], tokens[1], curYear)
        if (f2Parsed != null) {
            val (month, rawEpochMs) = f2Parsed
            if (lastF2Month == 12 && month == 1) {
                curYear += 1
                timeMs = parseFormat2WallTimeMs(tokens[0], tokens[1], curYear)?.second ?: rawEpochMs
            } else {
                timeMs = rawEpochMs
            }
            lastF2Month = month
            startIdx = 2
        } else {
            timeMs = parseBatteryHistoryTimeMs(tokens[0]) ?: continue
            startIdx = 1
            if (startIdx < tokens.size && tokens[startIdx].startsWith("(") && tokens[startIdx].endsWith(")")) {
                startIdx++
            }
        }

        if (curMs >= 0L && timeMs < curMs) {
            offStartMs = -1L
            offStartChargeMah = -1
            offStartChargeSettled = false
            offStartVoltMv = -1
            offStartVoltSettled = false
            offStartLevel = -1
            offHadCharging = false
        }
        curMs = timeMs

        if (startIdx < tokens.size && HIST_LEVEL_RE.matches(tokens[startIdx])) {
            val lvl = tokens[startIdx].toIntOrNull()
            if (lvl != null && lvl in 0..100) {
                curLevel = lvl
            }
            startIdx++
        }

        var sawScreenOn = false
        var sawScreenOff = false
        var sawChargeOnLine = false
        var sawVoltOnLine = false
        var hasBaselineFields = false
        for (i in startIdx until tokens.size) {
            val tok = tokens[i]
            when {
                tok == "+screen" -> sawScreenOn = true
                tok == "-screen" -> sawScreenOff = true
                tok == "+charging" -> charging = true
                tok == "-charging" -> charging = false
                tok.startsWith("status=") -> {
                    hasBaselineFields = true
                    charging = (tok == "status=charging")
                }
                tok.startsWith("plug=") -> {
                    hasBaselineFields = true
                    plugged = (tok != "plug=none")
                }
                tok.startsWith("plugged=") -> {
                    hasBaselineFields = true
                    plugged = (tok != "plugged=none")
                }
                tok.startsWith("charge=") -> {
                    tok.removePrefix("charge=").toIntOrNull()?.takeIf { it > 0 }?.let {
                        curChargeMah = it
                        sawChargeOnLine = true
                    }
                }
                tok.startsWith("volt=") -> {
                    tok.removePrefix("volt=").toIntOrNull()?.takeIf { it > 0 }?.let {
                        curVoltMv = it
                        sawVoltOnLine = true
                    }
                }
            }
        }

        val isChargingNow = plugged || charging

        if (awaitingInitialStateAfterReset && hasBaselineFields) {
            awaitingInitialStateAfterReset = false
            if (sawScreenOn) {
                screenOn = true
                offStartMs = -1L
            } else {
                screenOn = false
                offStartMs = curMs
                offStartChargeMah = curChargeMah
                offStartChargeSettled = sawChargeOnLine
                offStartVoltMv = curVoltMv
                offStartVoltSettled = sawVoltOnLine
                offStartLevel = curLevel
                offHadCharging = isChargingNow
            }
            continue
        }

        if (sawScreenOff) {
            screenOn = false
            offStartMs = curMs
            offStartChargeMah = curChargeMah
            offStartChargeSettled = sawChargeOnLine
            offStartVoltMv = curVoltMv
            offStartVoltSettled = sawVoltOnLine
            offStartLevel = curLevel
            offHadCharging = isChargingNow
        } else if (sawScreenOn) {
            if (offStartMs >= 0L && !offHadCharging) {
                val durationMs = curMs - offStartMs
                if (durationMs >= SCREEN_OFF_MIN_DURATION_MS) {
                    val drainMah = when {
                        offStartChargeMah > 0 && curChargeMah > 0 && offStartChargeMah >= curChargeMah -> {
                            (offStartChargeMah - curChargeMah).toDouble()
                        }
                        batteryCapacityMah > 0.0 && offStartLevel >= 0 && curLevel >= 0 && offStartLevel >= curLevel -> {
                            batteryCapacityMah * (offStartLevel - curLevel) / 100.0
                        }
                        else -> null
                    }
                    if (drainMah != null && kotlin.math.round(drainMah) > 0L) {
                        val vStart = normalizeSingleCellVoltageV(offStartVoltMv)
                        val vEnd = normalizeSingleCellVoltageV(curVoltMv)
                        val avgVoltageV = when {
                            vStart != null && vEnd != null -> (vStart + vEnd) / 2.0
                            vStart != null -> vStart
                            vEnd != null -> vEnd
                            else -> SCREEN_OFF_NOMINAL_VOLTAGE_V
                        }
                        val durationHours = durationMs / 3_600_000.0
                        val avgWatts = (drainMah / 1000.0) * avgVoltageV / durationHours
                        lastValid = LastScreenOffStats(
                            durationMs = durationMs,
                            drainMah = drainMah,
                            avgWatts = avgWatts,
                        )
                    }
                }
            }
            screenOn = true
            offStartMs = -1L
            offStartChargeMah = -1
            offStartChargeSettled = false
            offStartVoltMv = -1
            offStartVoltSettled = false
            offStartLevel = -1
            offHadCharging = false
        } else if (screenOn == false && offStartMs >= 0L) {
            if (isChargingNow) {
                offHadCharging = true
            } else if (offHadCharging) {
                offStartMs = curMs
                offStartChargeMah = curChargeMah
                offStartChargeSettled = sawChargeOnLine
                offStartVoltMv = curVoltMv
                offStartVoltSettled = sawVoltOnLine
                offStartLevel = curLevel
                offHadCharging = false
            } else {
                val sinceOffMs = curMs - offStartMs
                // ColorOS settles the trailing screen-on charge/voltage sample ~20-500ms after -screen.
                if (sawChargeOnLine && curChargeMah > 0
                    && ((offStartChargeMah <= 0 && sinceOffMs <= 5_000L)
                        || (!offStartChargeSettled && sinceOffMs <= 2_000L))
                ) {
                    offStartChargeMah = curChargeMah
                    offStartChargeSettled = true
                }
                if (sawVoltOnLine && curVoltMv > 0
                    && ((offStartVoltMv <= 0 && sinceOffMs <= 5_000L)
                        || (!offStartVoltSettled && sinceOffMs <= 2_000L))
                ) {
                    offStartVoltMv = curVoltMv
                    offStartVoltSettled = true
                }
            }
        }
    }
    return lastValid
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
        echo "DOZE_CONST=$(settings get global device_idle_constants 2>/dev/null)"
        echo "FORCED_STANDBY=$(settings get global forced_app_standby_enabled 2>/dev/null)"
        if pm path com.google.android.gms >/dev/null 2>&1; then
          echo "GMS_INST=1"
          echo "GMS_RUN=$(dumpsys activity services com.google.android.gms 2>/dev/null | grep 'ServiceRecord{' | grep -cE '$gmsPattern')"
        else
          echo "GMS_INST=0"
          echo "GMS_RUN=0"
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
        if echo "${'$'}all_sys_pkgs" | grep -qx "package:com.oplus.battery"; then
          echo "BAT_PKG_PRESENT=1"
          if echo "${'$'}enabled_sys_pkgs" | grep -qx "package:com.oplus.battery"; then
            echo "BAT_PKG_ENABLED=1"
          else
            echo "BAT_PKG_ENABLED=0"
          fi
        else
          echo "BAT_PKG_PRESENT=0"
          echo "BAT_PKG_ENABLED=1"
        fi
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
        bat_cap=$(cat /sys/class/power_supply/battery/charge_full /sys/class/power_supply/battery/charge_full_design 2>/dev/null | head -n 1)
        echo "BAT_CAP_RAW=${'$'}bat_cap"
        echo "BAT_HIST_BEGIN"
        dumpsys batterystats --history 2>/dev/null | grep -E 'RESET:TIME:| [+-]screen( |$)|charge=|volt=|status=|plug=' | tail -n 5000
        echo "BAT_HIST_END"
    """.trimIndent()
    val raw = runRoot(script) ?: return BatterySnapshot(hasRoot = false, hasCellular = hasCellular)
    val values = HashMap<String, String>()
    val histLines = ArrayList<String>()
    var inHist = false
    for (line in raw.lineSequence()) {
        val trimmed = line.trim()
        if (trimmed == "BAT_HIST_BEGIN") {
            inHist = true
            continue
        }
        if (trimmed == "BAT_HIST_END") {
            inHist = false
            continue
        }
        if (inHist) {
            histLines.add(line)
        } else {
            val idx = line.indexOf('=')
            if (idx > 0) {
                values[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
            }
        }
    }
    if (values["UID"] != "0") return BatterySnapshot(hasRoot = false, hasCellular = hasCellular)

    val batCapRaw = values["BAT_CAP_RAW"]?.toLongOrNull() ?: 0L
    val batCapMah = when {
        batCapRaw > 100_000L -> batCapRaw / 1000.0
        batCapRaw > 0L -> batCapRaw.toDouble()
        else -> 5000.0
    }
    val lastScreenOff = parseLastScreenOffStats(histLines, batCapMah)

    val runningGms = values["GMS_RUN"]?.toIntOrNull() ?: 0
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
        lastScreenOff = lastScreenOff,
        adbWifiEnabled = values["ADB_WIFI"] == "1",
        adbWifiAutoOffEnabled = ctx.settingsPrefs().getBoolean(
            com.rikumi.colorosmod.hooks.AdbWifiAutoOffHooks.KEY,
            false,
        ),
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
        gmsInstalled = gmsInstalled,
        runningRedundantGmsCount = runningGms,
        verboseLogsReduced = logsReduced,
        verboseLogsOverridden = logsOverridden,
        residualAonActive = aonMissing && values["AON_ON"] == "1",
        calendarMissingWithChargeProtection = calMissing && values["CHARGE_PROT"] == "1",
        aodAllDayEnabled = aodImmediateOn,
        aodSwitchEnabled = aodSwitchOn,
        hasCellular = hasCellular,
        batteryPkgPresent = values["BAT_PKG_PRESENT"] == "1",
        batteryPkgDisabled = values["BAT_PKG_PRESENT"] == "1" && values["BAT_PKG_ENABLED"] != "1",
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
    s.lastScreenOff?.let { stats ->
        val totalMinutes = (stats.durationMs / 60_000L).toInt().coerceAtLeast(1)
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        val drainRounded = kotlin.math.round(stats.drainMah).toInt().coerceAtLeast(0)
        val powerText = formatPowerWatts(stats.avgWatts)
        val (levelRes, severity) = when {
            stats.avgWatts < SCREEN_OFF_LOW_POWER_W -> {
                R.string.battery_scan_screen_off_level_low to BatteryScanSeverity.PASS
            }
            stats.avgWatts <= SCREEN_OFF_MODERATE_POWER_W -> {
                R.string.battery_scan_screen_off_level_mid to BatteryScanSeverity.MODERATE
            }
            else -> {
                R.string.battery_scan_screen_off_level_high to BatteryScanSeverity.HIGH
            }
        }
        val title = if (hours > 0) {
            ctx.getString(R.string.battery_scan_screen_off_title_hm, hours, minutes, drainRounded)
        } else {
            ctx.getString(R.string.battery_scan_screen_off_title_m, minutes, drainRounded)
        }
        items += BatteryScanItem(
            id = "last_screen_off",
            title = title,
            summary = ctx.getString(
                R.string.battery_scan_screen_off_summary,
                powerText,
                ctx.getString(levelRes),
            ),
            severity = severity,
        )
    }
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

    items += if (s.adbWifiAutoOffEnabled) {
        BatteryScanItem(
            id = "adb_wifi_auto_off",
            title = ctx.getString(R.string.battery_scan_adb_auto_off_title),
            summary = ctx.getString(R.string.battery_scan_adb_auto_off_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        BatteryScanItem(
            id = "adb_wifi_auto_off",
            title = ctx.getString(R.string.battery_scan_adb_auto_off_title),
            summary = ctx.getString(R.string.battery_scan_adb_auto_off_warn),
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.ENABLE_ADB_WIFI_AUTO_OFF,
        )
    }

    val sep = ctx.getString(R.string.battery_scan_list_sep)
    val gmsProblems = mutableListOf<String>()
    if (!s.networkRecDisabled) {
        gmsProblems += ctx.getString(R.string.battery_scan_gms_issue_netrec)
    }
    if (s.emptyMultiAppCount > 0) {
        gmsProblems += ctx.getString(R.string.battery_scan_gms_issue_multiapp, s.emptyMultiAppCount)
    }
    if (s.gmsInstalled && s.runningRedundantGmsCount > 0) {
        gmsProblems += ctx.getString(R.string.battery_scan_gms_issue_services, s.runningRedundantGmsCount)
    }
    items += if (gmsProblems.isEmpty()) {
        BatteryScanItem(
            id = "gms_all",
            title = ctx.getString(R.string.battery_scan_gms_title),
            summary = ctx.getString(
                if (s.gmsInstalled) R.string.battery_scan_gms_ok else R.string.battery_scan_gms_ok_no_gms,
            ),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        BatteryScanItem(
            id = "gms_all",
            title = ctx.getString(R.string.battery_scan_gms_title),
            summary = ctx.getString(R.string.battery_scan_detected_format, gmsProblems.joinToString(sep)),
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.FIX_GMS_ISSUES,
        )
    }

    val scanProblems = mutableListOf<String>()
    if (!s.wifiScanAlwaysOff || !s.bleScanAlwaysOff) {
        scanProblems += ctx.getString(R.string.battery_scan_wifibt_issue_always)
    }
    if (!s.wifiAutoSwitchOff) {
        scanProblems += ctx.getString(R.string.battery_scan_wifibt_issue_autoswitch)
    }
    if (s.staleCompanionDevices.isNotEmpty()) {
        val deviceNames = s.staleCompanionDevices.joinToString(sep)
        scanProblems += ctx.getString(R.string.battery_scan_wifibt_issue_companion, deviceNames)
    }
    if (!s.freezerEnabled) {
        scanProblems += ctx.getString(R.string.battery_scan_wifibt_issue_freezer)
    }
    items += if (scanProblems.isEmpty()) {
        BatteryScanItem(
            id = "wifi_bt_scan",
            title = ctx.getString(R.string.battery_scan_wifibt_title),
            summary = ctx.getString(R.string.battery_scan_wifibt_ok),
            severity = BatteryScanSeverity.PASS,
        )
    } else {
        BatteryScanItem(
            id = "wifi_bt_scan",
            title = ctx.getString(R.string.battery_scan_wifibt_title),
            summary = ctx.getString(R.string.battery_scan_detected_format, scanProblems.joinToString(sep)),
            severity = BatteryScanSeverity.WARN,
            quickFix = BatteryQuickFix.FIX_WIFI_BT_SCAN,
        )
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

    if (s.batteryPkgPresent) {
        items += if (!s.batteryPkgDisabled) {
            BatteryScanItem(
                id = "oplus_battery",
                title = ctx.getString(R.string.battery_scan_battery_pkg_title),
                summary = ctx.getString(R.string.battery_scan_battery_pkg_ok),
                severity = BatteryScanSeverity.PASS,
            )
        } else {
            BatteryScanItem(
                id = "oplus_battery",
                title = ctx.getString(R.string.battery_scan_battery_pkg_title),
                summary = ctx.getString(R.string.battery_scan_battery_pkg_warn),
                severity = BatteryScanSeverity.WARN,
                quickFix = BatteryQuickFix.ENABLE_BATTERY_PKG,
            )
        }
    }

    if (s.hasCellular || s.cellularPowerPkgPresent) {
        val cellProblems = mutableListOf<String>()
        if (s.cellularPowerPkgPresent && s.disabledCellularPowerPkgs.isNotEmpty()) {
            val shortList = s.disabledCellularPowerPkgs.map { compactPowerDepName(it) }
            val displayNames = if (shortList.size <= 3) {
                shortList.joinToString(sep)
            } else {
                ctx.getString(
                    R.string.battery_scan_list_more,
                    shortList.take(3).joinToString(sep),
                    shortList.size,
                )
            }
            cellProblems += ctx.getString(R.string.battery_scan_cell_issue_pkgs, displayNames)
        }
        if (s.hasCellular && !s.lightSmart5gEnabled) {
            cellProblems += ctx.getString(R.string.battery_scan_cell_issue_smart5g)
        }
        val titleRes = if (s.hasCellular) {
            R.string.battery_scan_cell_title
        } else {
            R.string.battery_scan_cell_title_wifi
        }
        items += if (cellProblems.isEmpty()) {
            BatteryScanItem(
                id = "cellular_power",
                title = ctx.getString(titleRes),
                summary = ctx.getString(
                    if (s.hasCellular) R.string.battery_scan_cell_ok else R.string.battery_scan_cell_ok_wifi,
                ),
                severity = BatteryScanSeverity.PASS,
            )
        } else {
            BatteryScanItem(
                id = "cellular_power",
                title = ctx.getString(titleRes),
                summary = ctx.getString(R.string.battery_scan_detected_format, cellProblems.joinToString(sep)),
                severity = BatteryScanSeverity.WARN,
                quickFix = BatteryQuickFix.FIX_CELLULAR_POWER,
            )
        }
    }

    if (s.aodSwitchEnabled) {
        items += if (!s.aodAllDayEnabled) {
            BatteryScanItem(
                id = "aod_allday",
                title = ctx.getString(R.string.battery_scan_aod_title),
                summary = ctx.getString(R.string.battery_scan_aod_ok),
                severity = BatteryScanSeverity.PASS,
            )
        } else {
            BatteryScanItem(
                id = "aod_allday",
                title = ctx.getString(R.string.battery_scan_aod_title),
                summary = ctx.getString(R.string.battery_scan_aod_warn),
                severity = BatteryScanSeverity.WARN,
                quickFix = BatteryQuickFix.FIX_AOD_TAP_TO_SHOW,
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

private fun enableAdbWifiAutoOff(ctx: Context): Boolean {
    ctx.settingsPrefs().edit()
        .putBoolean(com.rikumi.colorosmod.hooks.AdbWifiAutoOffHooks.KEY, true)
        .commit()
    SettingsProvider.notifySettingsChanged(ctx)
    return true
}

private fun fixNetworkRecDisabled(ctx: Context): Boolean {
    val ok = runRoot("settings put global network_recommendations_enabled -1") != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_NET_REC, true)
    return ok
}

private fun fixScanAlwaysDisabled(ctx: Context): Boolean {
    val ok = runRoot("settings put global wifi_scan_always_enabled 0; settings put global ble_scan_always_enabled 0") != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_SCAN_OFF, true)
    return ok
}

private fun fixWifiAutoSwitchDisabled(ctx: Context): Boolean {
    val ok = runRoot(
        "settings put global wifi_auto_change_access_point 0; " +
            "settings put global wifi_auto_change_network 0",
    ) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_WIFI_AUTO_SWITCH_OFF, true)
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

private fun fixFreezerEnabled(ctx: Context): Boolean {
    val ok = runRoot(
        "settings put global cached_apps_freezer enabled; settings put global settings_enable_monitor_phantom_procs false",
    ) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_FREEZER, true)
    return ok
}

private fun buildRedundantGmsDisableCommand(): String =
    GMS_REDUNDANT_SERVICES.joinToString("; ") { "pm disable '$it' 2>/dev/null || true" }

private fun fixRedundantGmsDisabled(ctx: Context): Boolean {
    val ok = runRoot(buildRedundantGmsDisableCommand()) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_REDUNDANT_GMS, true)
    return ok
}

private fun buildVerboseLogsReduceCommand(): String {
    val infoCmd = VERBOSE_LOG_TAGS.joinToString("; ") { tag ->
        "setprop 'persist.log.tag.$tag' W; setprop 'log.tag.$tag' W"
    }
    val warnCmd = VERBOSE_WARN_LOG_TAGS.joinToString("; ") { tag ->
        "setprop 'persist.log.tag.$tag' E; setprop 'log.tag.$tag' E"
    }
    return "$infoCmd; $warnCmd"
}

private fun fixVerboseLogsReduced(ctx: Context): Boolean {
    val ok = runRoot(buildVerboseLogsReduceCommand()) != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_VERBOSE_LOGS, true)
    return ok
}

private fun fixAodAvoidAllDay(ctx: Context): Boolean {
    val raw = runRoot(
        """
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
    val curEs = map["ES"]?.toIntOrNull() ?: 0
    val curTime = map["TIME"]?.toIntOrNull() ?: 0
    val panoSupport = map["PANO"] == "1"
    // 仅关闭全天显示（Setting_AodEnableImmediate=0），不修改 Setting_AodState，完整保留全景息屏样式与独立点击亮屏设置。
    val targetEs = if (curEs > 0) curEs else if (panoSupport) 2 else 1
    val setEsCmd = if (curTime == 1) "" else "; settings put secure Setting_AodUserEnergySavingSet $targetEs"
    val ok = runRoot("settings put secure Setting_AodEnableImmediate 0$setEsCmd") != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_AOD_NO_ALLDAY, true)
    return ok
}

private fun fixResidualAonDisabled(ctx: Context): Boolean {
    val ok = runRoot("settings put secure aon_rules_settings '$AON_DISABLED_JSON'") != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_RESIDUAL_AON, true)
    return ok
}

private fun applySmartChargeProtectionDisabled(): Boolean =
    runRoot("settings put system smart_charge_protection_switch_state 0") != null

private fun fixLightSmart5gEnabled(ctx: Context): Boolean {
    val ok = runRoot("settings put system oplus.radio.light_smart5g_switch 1") != null
    if (ok) setBatteryPersistFlag(ctx, PREF_PERSIST_SMART_5G, true)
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
        cmds += buildVerboseLogsReduceCommand()
    }
    if (prefs.getBoolean(PREF_PERSIST_REDUNDANT_GMS, false)) {
        cmds += buildRedundantGmsDisableCommand()
    }
    if (prefs.getBoolean(com.rikumi.colorosmod.hooks.BatteryBlacklistHooks.KEY, false)) {
        val protectedPkgs = prefs.getStringSet(
            SettingsProvider.PREF_BATTERY_PROTECTED_PROHIBIT_PKGS,
            emptySet(),
        ).orEmpty().filter { it.matches(Regex("^[A-Za-z0-9._-]+$")) }.sorted()
        if (protectedPkgs.isNotEmpty()) {
            cmds += buildProtectedProhibitRestoreCommand(protectedPkgs)
        }
    }
    return cmds.joinToString("; ")
}

private fun buildProtectedProhibitRestoreCommand(pkgs: List<String>): String {
    val pkgList = pkgs.joinToString(" ")
    return """
        {
        f=/data/oplus/os/battery/allow_prohibit_app.xml
        changed=0
        for p in $pkgList; do
          pm path "${'$'}p" >/dev/null 2>&1 || continue
          cmd appops set "${'$'}p" RUN_IN_BACKGROUND ignore 2>/dev/null || true
          cmd appops set "${'$'}p" RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true
          dumpsys deviceidle whitelist "-${'$'}p" >/dev/null 2>&1 || true
          if [ -f "${'$'}f" ]; then
            if ! grep -Fq "<prohibit>${'$'}p</prohibit>" "${'$'}f" || grep -Fq "<allow>${'$'}p</allow>" "${'$'}f"; then
              tmp="${'$'}f.cm_tmp"
              awk -v pkg="${'$'}p" '
                BEGIN {
                  pkg_re = pkg
                  gsub(/\./, "\\.", pkg_re)
                }
                {
                  gsub("<allow>" pkg_re "</allow>", "")
                  gsub("<prohibit>" pkg_re "</prohibit>", "")
                  gsub("<intelligent>" pkg_re "</intelligent>", "")
                  if (!inserted && index(${'$'}0, "</gs>") > 0) {
                    sub("</gs>", "<prohibit>" pkg "</prohibit></gs>")
                    inserted = 1
                  }
                  print
                }
              ' "${'$'}f" > "${'$'}tmp" 2>/dev/null && mv "${'$'}tmp" "${'$'}f" && changed=1 || rm -f "${'$'}tmp"
            fi
          fi
        done
        if [ "${'$'}changed" = "1" ] && [ -f "${'$'}f" ]; then
          chown system:system "${'$'}f" 2>/dev/null || true
          chmod 644 "${'$'}f" 2>/dev/null || true
          restorecon "${'$'}f" 2>/dev/null || true
        fi
        }
    """.trimIndent()
}

@Composable
internal fun BatteryOptimizationScreen(
    onBack: () -> Unit,
    onOpenSystemKeepAliveApps: () -> Unit = {},
    showBack: Boolean = true,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val listScroll = rememberSettingsListScroll(listState)
    var snapshot by remember { mutableStateOf<BatterySnapshot?>(null) }
    var scanning by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var unlockPowerControlBlacklist by remember {
        mutableStateOf(
            ctx.settingsPrefs().getBoolean(
                com.rikumi.colorosmod.hooks.BatteryBlacklistHooks.KEY,
                false,
            ),
        )
    }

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
                                            BatteryQuickFix.ENABLE_ADB_WIFI_AUTO_OFF -> runAction {
                                                enableAdbWifiAutoOff(ctx)
                                            }
                                            BatteryQuickFix.FIX_GMS_ISSUES -> runAction {
                                                var ok = true
                                                if (!current.networkRecDisabled) ok = fixNetworkRecDisabled(ctx) && ok
                                                if (current.emptyMultiAppCount > 0) ok = cleanEmptyMultiAppUsers() && ok
                                                if (current.gmsInstalled && current.runningRedundantGmsCount > 0) {
                                                    ok = fixRedundantGmsDisabled(ctx) && ok
                                                }
                                                ok
                                            }
                                            BatteryQuickFix.FIX_WIFI_BT_SCAN -> runAction {
                                                var ok = true
                                                if (!current.wifiScanAlwaysOff || !current.bleScanAlwaysOff) {
                                                    ok = fixScanAlwaysDisabled(ctx) && ok
                                                }
                                                if (!current.wifiAutoSwitchOff) {
                                                    ok = fixWifiAutoSwitchDisabled(ctx) && ok
                                                }
                                                if (current.staleCompanionDevices.isNotEmpty()) {
                                                    ok = cleanStaleCompanionAssociations() && ok
                                                }
                                                if (!current.freezerEnabled) {
                                                    ok = fixFreezerEnabled(ctx) && ok
                                                }
                                                ok
                                            }
                                            BatteryQuickFix.REDUCE_VERBOSE_LOGS -> runAction { fixVerboseLogsReduced(ctx) }
                                            BatteryQuickFix.ENABLE_BATTERY_PKG -> runAction {
                                                enableOplusBatteryPackage()
                                            }
                                            BatteryQuickFix.FIX_CELLULAR_POWER -> runAction {
                                                var ok = true
                                                if (current.disabledCellularPowerPkgs.isNotEmpty()) {
                                                    ok = enableCellularPowerPackages(current.disabledCellularPowerPkgs) && ok
                                                }
                                                if (current.hasCellular && !current.lightSmart5gEnabled) {
                                                    ok = fixLightSmart5gEnabled(ctx) && ok
                                                }
                                                ok
                                            }
                                            BatteryQuickFix.FIX_AOD_TAP_TO_SHOW -> runAction {
                                                fixAodAvoidAllDay(ctx)
                                            }
                                            BatteryQuickFix.DISABLE_RESIDUAL_AON -> runAction { fixResidualAonDisabled(ctx) }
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
                    SettingsItemDivider()
                    SettingsSwitchPreference(
                        checked = unlockPowerControlBlacklist,
                        onCheckedChange = { target ->
                            unlockPowerControlBlacklist = target
                            ctx.settingsPrefs().edit()
                                .putBoolean(com.rikumi.colorosmod.hooks.BatteryBlacklistHooks.KEY, target)
                                .commit()
                            SettingsProvider.notifySettingsChanged(ctx)
                        },
                        title = stringResource(R.string.battery_agg_unlock_blacklist_title),
                        enabled = !busy,
                    )
                    SettingsItemDivider()
                    ArrowPreference(
                        title = stringResource(R.string.ui_system_keepalive_apps),
                        onClick = onOpenSystemKeepAliveApps,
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
        BatteryScanSeverity.MODERATE -> ScanModerateCircleIcon
        BatteryScanSeverity.WARN -> ScanWarnCircleIcon
        BatteryScanSeverity.HIGH -> ScanHighCircleIcon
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
                    maxLines = 3,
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
