package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBoolCached;
import static com.rikumi.colorosmod.XposedInit.readIntCached;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SyncRequest;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;

import com.rikumi.colorosmod.XposedInit;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntPredicate;

/**
 * Restores Global-equivalent push notification reliability for Gmail on ColorOS CN:
 * <ol>
 *   <li>Exempts {@code com.google.android.gm} from cold-start broadcast and JobScheduler
 *       {@code bindService} ({@code bsfj}) interception in {@code OplusAppStartupManager}.</li>
 *   <li>Exempts Gmail from CN Hans component restrictions, broadcast proxying, 3-day whitelist
 *       eviction, and power-save whitelist demotion.</li>
 *   <li>Exempts Gmail jobs (including {@code SyncJobService}) from {@code OplusOSenseRestriction}.</li>
 *   <li>Prevents CN {@code onUidGone} ({@code reason=10020}) notification removal and
 *       {@code com.heytap.mcs} assistant interception for Gmail notifications.</li>
 * </ol>
 */
public final class GmailPushFixHooks {
    public static final String KEY = "fix_gmail_push_enabled";
    public static final String KEY_FALLBACK_SYNC_MINUTES = "gmail_fallback_sync_minutes";

    public static final int FALLBACK_SYNC_OFF = 0;
    public static final int FALLBACK_SYNC_15M = 15;
    public static final int FALLBACK_SYNC_30M = 30;
    public static final int FALLBACK_SYNC_60M = 60;

    static final String GMAIL_PACKAGE = "com.google.android.gm";
    private static final String GOOGLE_ACCOUNT_TYPE = "com.google";
    private static final String GMAIL_SYNC_AUTHORITY = "gmail-ls";
    private static final String ACTION_FALLBACK_SYNC =
            "com.rikumi.colorosmod.action.GMAIL_FALLBACK_SYNC";
    private static final int FALLBACK_SYNC_REQUEST_CODE = 0x474D5359;
    private static final long FALLBACK_SYNC_BYPASS_WINDOW_MS = 60_000L;
    private static final long FALLBACK_SYNC_WAKELOCK_TIMEOUT_MS = 10_000L;
    private static final long SCHEDULER_RETRY_DELAY_MS = 5_000L;
    private static final long SYNC_TOGGLE_DELAY_MS = 500L;

    // NotificationManagerService cancel reason for CN onUidGone process exit.
    static final int CANCEL_REASON_UID_GONE = 10020;
    // OplusHansRestriction.HANS_RESTRICTION_BLOCK_NET: keeps Global-style net check while
    // clearing Activity/Service/Provider/Broadcast/Alarm/Sync/Job/Binder restriction bits.
    static final int HANS_NET_ONLY_FLAG = 256;

    private static final String APP_STARTUP_MANAGER_CLASS =
            "com.android.server.am.OplusAppStartupManager";
    private static final String HANS_RESTRICTION_CLASS =
            "com.android.server.hans.OplusHansRestriction";
    private static final String HANS_SCENE_MANAGER_CLASS =
            "com.android.server.hans.scene.HansSceneManager";
    private static final String HANS_DB_CONFIG_CLASS =
            "com.android.server.hans.OplusHansDBConfig";
    private static final String PROXY_BROADCAST_CLASS =
            "com.android.server.am.OplusProxyBroadcast";
    private static final String OSENSE_RESTRICTION_CLASS =
            "com.android.server.job.restrictions.OplusOSenseRestriction";
    private static final String NMS_EXT_CLASS =
            "com.android.server.notification.OplusNotificationManagerServiceExtImpl";

    private static volatile boolean hooksInstalled;
    private static volatile ClassLoader systemClassLoader;
    private static volatile Boolean lastEnabled;
    private static volatile int lastFallbackSyncMinutes = -1;
    private static volatile Object notProxyResultEnum;
    private static final AtomicBoolean hansRestoreRunning = new AtomicBoolean(false);

    private static final Object fallbackSyncLock = new Object();
    private static HandlerThread fallbackSyncThread;
    private static Handler fallbackSyncHandler;
    private static BroadcastReceiver fallbackSyncReceiver;
    private static PendingIntent fallbackSyncPendingIntent;
    private static volatile long scheduledFallbackTriggerMillis = -1L;
    private static volatile long fallbackSyncBypassUntilElapsedMs = 0L;
    private static final Runnable retryScheduleRunnable =
            () -> updateFallbackScheduleOnWorker(getFallbackSyncMinutes(), false);

    private GmailPushFixHooks() {}

    static int normalizeFallbackSyncMinutes(int minutes) {
        if (minutes == FALLBACK_SYNC_15M
                || minutes == FALLBACK_SYNC_30M
                || minutes == FALLBACK_SYNC_60M) {
            return minutes;
        }
        return FALLBACK_SYNC_OFF;
    }

    static long computeNextAlignedTriggerMillis(
            long baseMillis, int intervalMinutes, TimeZone timeZone) {
        int normalized = normalizeFallbackSyncMinutes(intervalMinutes);
        if (normalized <= 0) return -1L;
        TimeZone tz = timeZone != null ? timeZone : TimeZone.getDefault();
        Calendar cal = Calendar.getInstance(tz);
        cal.setTimeInMillis(baseMillis);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        int minute = cal.get(Calendar.MINUTE);
        int nextMinute = ((minute / normalized) + 1) * normalized;
        if (nextMinute >= 60) {
            cal.set(Calendar.MINUTE, 0);
            cal.add(Calendar.HOUR_OF_DAY, 1);
        } else {
            cal.set(Calendar.MINUTE, nextMinute);
        }
        long trigger = cal.getTimeInMillis();
        while (trigger <= baseMillis) {
            cal.add(Calendar.MINUTE, normalized);
            trigger = cal.getTimeInMillis();
        }
        return trigger;
    }

    static boolean isTargetPackage(String packageName) {
        return GMAIL_PACKAGE.equals(packageName);
    }

    static boolean shouldBypassStartupReceiver(boolean enabled, String packageName, String type) {
        if (!enabled || !isTargetPackage(packageName)) return false;
        return "startProcess".equals(type)
                || "handleSpecialBroadcast".equals(type)
                || "skipSpecialBroadcast".equals(type);
    }

    static boolean shouldBypassStartupService(boolean enabled, String packageName, String type) {
        if (!enabled || !isTargetPackage(packageName)) return false;
        return "bindService".equals(type) || "startService".equals(type);
    }

    static int hansRestrictionFlagOverride(boolean enabled, String packageName) {
        return (enabled && isTargetPackage(packageName)) ? HANS_NET_ONLY_FLAG : -1;
    }

    static boolean shouldKeepNotification(boolean enabled, String packageName, int reason) {
        return enabled && reason == CANCEL_REASON_UID_GONE && isTargetPackage(packageName);
    }

    static boolean shouldSuppressMcsForward(boolean enabled, String packageName) {
        return enabled && isTargetPackage(packageName);
    }

    static List<Object> filterOutGmailUids(List<?> input, IntPredicate isGmailUid) {
        if (input == null || input.isEmpty() || isGmailUid == null) return null;
        ArrayList<Object> filtered = null;
        for (int i = 0; i < input.size(); i++) {
            Object item = input.get(i);
            boolean match = (item instanceof Number) && isGmailUid.test(((Number) item).intValue());
            if (match) {
                if (filtered == null) {
                    filtered = new ArrayList<>(input.size() - 1);
                    for (int j = 0; j < i; j++) {
                        filtered.add(input.get(j));
                    }
                }
            } else if (filtered != null) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    public static synchronized void hook(ClassLoader loader) {
        if (loader == null) return;
        systemClassLoader = loader;
        if (hooksInstalled) return;

        boolean startupOk = hookAppStartupManager(loader);
        boolean hansRestrictionOk = hookHansRestriction(loader);
        boolean proxyBroadcastOk = hookProxyBroadcast(loader);
        boolean hansSceneOk = hookHansSceneManager(loader);
        boolean osenseOk = hookOsenseRestriction(loader);
        boolean notificationOk = hookNotificationExt(loader);

        hooksInstalled = startupOk || hansRestrictionOk || proxyBroadcastOk
                || hansSceneOk || osenseOk || notificationOk;
        if (hooksInstalled) {
            log("HOOK OK GmailPushFixHooks (startup=" + startupOk
                    + ", hansRestriction=" + hansRestrictionOk
                    + ", proxyBroadcast=" + proxyBroadcastOk
                    + ", hansScene=" + hansSceneOk
                    + ", osense=" + osenseOk
                    + ", notification=" + notificationOk + ")");
        }
    }

    public static void onSettingsChanged() {
        boolean enabled = isEnabled();
        Boolean previous = lastEnabled;
        if (previous == null || previous != enabled) {
            lastEnabled = enabled;
            if (enabled) {
                scheduleHansRestore(Boolean.FALSE.equals(previous));
            }
        }

        int fallbackMinutes = getFallbackSyncMinutes();
        int previousMinutes = lastFallbackSyncMinutes;
        boolean needsSchedule = previousMinutes != fallbackMinutes
                || (fallbackMinutes > 0 && scheduledFallbackTriggerMillis <= 0L);
        if (needsSchedule) {
            lastFallbackSyncMinutes = fallbackMinutes;
            postFallbackScheduleUpdate(fallbackMinutes, true);
        }
    }

    private static boolean isEnabled() {
        return readBoolCached(KEY, false);
    }

    private static int getFallbackSyncMinutes() {
        return normalizeFallbackSyncMinutes(readIntCached(KEY_FALLBACK_SYNC_MINUTES, FALLBACK_SYNC_OFF));
    }

    private static boolean isFallbackSyncBypassActive() {
        return SystemClock.elapsedRealtime() < fallbackSyncBypassUntilElapsedMs;
    }

    private static boolean shouldBypassSyncPath() {
        return isEnabled() || isFallbackSyncBypassActive();
    }

    private static boolean hookAppStartupManager(ClassLoader loader) {
        boolean ok = false;
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(APP_STARTUP_MANAGER_CLASS, loader);
            if (cls == null) return false;

            XposedBridge.hookAllMethods(cls, "shouldPreventSendReceiver", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 5) return;
                    String type = param.args[4] instanceof String ? (String) param.args[4] : null;
                    String pkg = resolveBroadcastTargetPackage(param.args[1], param.args[2], param.args[3]);
                    if (shouldBypassStartupReceiver(true, pkg, type)) {
                        param.setResult(false);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "shouldPreventStartService", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!shouldBypassSyncPath() || param.args == null || param.args.length < 7) return;
                    String type = param.args[6] instanceof String ? (String) param.args[6] : null;
                    String pkg = resolveServiceTargetPackage(param.args[0], param.args[5]);
                    if (shouldBypassStartupService(true, pkg, type)) {
                        param.setResult(false);
                    }
                }
            });
            ok = true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks startup: " + error);
        }
        return ok;
    }

    private static boolean hookHansRestriction(ClassLoader loader) {
        boolean ok = false;
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(HANS_RESTRICTION_CLASS, loader);
            if (cls == null) return false;

            XposedBridge.hookAllMethods(cls, "getRestrictionFlagByRegion", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) return;
                    int override = hansRestrictionFlagOverride(isEnabled(), (String) param.args[0]);
                    if (override >= 0) {
                        param.setResult(override);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "isAllowedJob", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled()) return;
                    String pkg = findStringArg(param.args, 1);
                    if (isTargetPackage(pkg)) {
                        param.setResult(true);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "isAllowedAlarm", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled()) return;
                    String pkg = findStringArg(param.args, 2);
                    if (isTargetPackage(pkg)) {
                        param.setResult(true);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "isAllowedSync", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!shouldBypassSyncPath()) return;
                    String pkg = findStringArg(param.args, 1);
                    if (isTargetPackage(pkg)) {
                        param.setResult(true);
                    }
                }
            });
            ok = true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks hansRestriction: " + error);
        }
        return ok;
    }

    private static boolean hookProxyBroadcast(ClassLoader loader) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(PROXY_BROADCAST_CLASS, loader);
            if (cls == null) return false;
            Object notProxy = resolveNotProxyEnum(loader);
            if (notProxy == null) return false;

            XposedBridge.hookAllMethods(cls, "shouldProxy", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null) return;
                    String pkg = findStringArg(param.args, 5);
                    if (!isTargetPackage(pkg) && param.args.length > 0 && param.args[0] instanceof Intent) {
                        pkg = resolveIntentPackage((Intent) param.args[0]);
                    }
                    if (isTargetPackage(pkg)) {
                        param.setResult(notProxy);
                    }
                }
            });
            return true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks proxyBroadcast: " + error);
            return false;
        }
    }

    private static boolean hookHansSceneManager(ClassLoader loader) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(HANS_SCENE_MANAGER_CLASS, loader);
            if (cls == null) return false;

            XposedBridge.hookAllMethods(cls, "removedUidFromWhitelistByUsage", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 2) return;
                    if (!Boolean.TRUE.equals(param.args[0])) return;
                    if (!(param.args[1] instanceof Number)) return;
                    int uid = ((Number) param.args[1]).intValue();
                    if (isGmailUid(loader, uid)) {
                        param.setResult(null);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "updateManagedMapForPowerSave", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 1) return;
                    if (!(param.args[0] instanceof List<?>)) return;
                    List<Object> filtered = filterOutGmailUids((List<?>) param.args[0],
                            uid -> isGmailUid(loader, uid));
                    if (filtered != null) {
                        param.args[0] = filtered;
                    }
                }
            });
            return true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks hansScene: " + error);
            return false;
        }
    }

    private static boolean hookOsenseRestriction(ClassLoader loader) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(OSENSE_RESTRICTION_CLASS, loader);
            if (cls == null) return false;

            XposedBridge.hookAllMethods(cls, "isJobRestricted", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!shouldBypassSyncPath() || param.args == null || param.args.length < 1 || param.args[0] == null) {
                        return;
                    }
                    String pkg = resolveJobSourcePackage(param.args[0]);
                    if (isTargetPackage(pkg)) {
                        param.setResult(false);
                    }
                }
            });
            return true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks osense: " + error);
            return false;
        }
    }

    private static boolean hookNotificationExt(ClassLoader loader) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(NMS_EXT_CLASS, loader);
            if (cls == null) return false;

            XposedBridge.hookAllMethods(cls, "shouldKeepNotifcationWhenForceStop", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 3) return;
                    if (!(param.args[2] instanceof Number)) return;
                    int reason = ((Number) param.args[2]).intValue();
                    String pkg = param.args[0] instanceof String ? (String) param.args[0] : null;
                    if (!isTargetPackage(pkg) && param.args[1] != null) {
                        pkg = resolveNotificationRecordPackage(param.args[1]);
                    }
                    if (shouldKeepNotification(true, pkg, reason)) {
                        param.setResult(true);
                    }
                }
            });

            XposedBridge.hookAllMethods(cls, "isForwardToMcsAssistants", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isEnabled() || param.args == null || param.args.length < 1) return;
                    if (!(param.args[0] instanceof StatusBarNotification)) return;
                    String pkg = ((StatusBarNotification) param.args[0]).getPackageName();
                    if (shouldSuppressMcsForward(true, pkg)) {
                        param.setResult(false);
                    }
                }
            });
            return true;
        } catch (Throwable error) {
            log("HOOK FAIL GmailPushFixHooks notification: " + error);
            return false;
        }
    }

    private static Handler ensureFallbackSyncHandler() {
        synchronized (fallbackSyncLock) {
            if (fallbackSyncHandler == null) {
                fallbackSyncThread = new HandlerThread(
                        "ColorOSMod-GmailFallbackSync", Process.THREAD_PRIORITY_BACKGROUND);
                fallbackSyncThread.start();
                fallbackSyncHandler = new Handler(fallbackSyncThread.getLooper());
            }
            return fallbackSyncHandler;
        }
    }

    private static void postFallbackScheduleUpdate(int intervalMinutes, boolean forceReschedule) {
        Handler handler = ensureFallbackSyncHandler();
        handler.removeCallbacks(retryScheduleRunnable);
        handler.post(() -> updateFallbackScheduleOnWorker(intervalMinutes, forceReschedule));
    }

    private static boolean ensureFallbackReceiverAndIntent(Context context, Handler handler) {
        synchronized (fallbackSyncLock) {
            if (fallbackSyncPendingIntent == null) {
                Intent intent = new Intent(ACTION_FALLBACK_SYNC).setPackage(context.getPackageName());
                fallbackSyncPendingIntent = PendingIntent.getBroadcast(
                        context,
                        FALLBACK_SYNC_REQUEST_CODE,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            }
            if (fallbackSyncReceiver == null) {
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context recvContext, Intent intent) {
                        if (intent == null) return;
                        String action = intent.getAction();
                        if (ACTION_FALLBACK_SYNC.equals(action)) {
                            handleFallbackAlarmOnWorker();
                        } else if (Intent.ACTION_TIME_CHANGED.equals(action)
                                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
                            int minutes = getFallbackSyncMinutes();
                            if (minutes > 0) {
                                updateFallbackScheduleOnWorker(minutes, true);
                            }
                        }
                    }
                };
                IntentFilter filter = new IntentFilter();
                filter.addAction(ACTION_FALLBACK_SYNC);
                filter.addAction(Intent.ACTION_TIME_CHANGED);
                filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
                if (Build.VERSION.SDK_INT >= 33) {
                    context.registerReceiver(receiver, filter, null, handler, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    context.registerReceiver(receiver, filter, null, handler);
                }
                fallbackSyncReceiver = receiver;
            }
            return fallbackSyncPendingIntent != null;
        }
    }

    private static void updateFallbackScheduleOnWorker(int intervalMinutes, boolean forceReschedule) {
        int normalized = normalizeFallbackSyncMinutes(intervalMinutes);
        Handler handler = ensureFallbackSyncHandler();
        handler.removeCallbacks(retryScheduleRunnable);

        long ident = Binder.clearCallingIdentity();
        try {
            Context context = resolveSystemContext();
            AlarmManager alarmManager = context != null
                    ? (AlarmManager) context.getSystemService(Context.ALARM_SERVICE) : null;
            if (context == null || alarmManager == null) {
                if (normalized > 0) {
                    handler.postDelayed(retryScheduleRunnable, SCHEDULER_RETRY_DELAY_MS);
                }
                return;
            }

            if (normalized <= 0) {
                cancelFallbackAlarmLocked(alarmManager);
                return;
            }

            if (!ensureFallbackReceiverAndIntent(context, handler)) {
                handler.postDelayed(retryScheduleRunnable, SCHEDULER_RETRY_DELAY_MS);
                return;
            }

            long now = System.currentTimeMillis();
            if (!forceReschedule && scheduledFallbackTriggerMillis > now) {
                return;
            }

            long nextTrigger = computeNextAlignedTriggerMillis(now, normalized, TimeZone.getDefault());
            scheduleFallbackAlarmLocked(alarmManager, nextTrigger);
        } catch (Throwable error) {
            log("GmailPushFixHooks schedule fallback sync failed: " + error);
            if (normalized > 0) {
                handler.postDelayed(retryScheduleRunnable, SCHEDULER_RETRY_DELAY_MS);
            }
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private static void scheduleFallbackAlarmLocked(AlarmManager alarmManager, long triggerAtMillis) {
        synchronized (fallbackSyncLock) {
            PendingIntent pi = fallbackSyncPendingIntent;
            if (pi == null || triggerAtMillis <= 0L) return;
            alarmManager.cancel(pi);
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi);
            scheduledFallbackTriggerMillis = triggerAtMillis;
        }
    }

    private static void cancelFallbackAlarmLocked(AlarmManager alarmManager) {
        synchronized (fallbackSyncLock) {
            PendingIntent pi = fallbackSyncPendingIntent;
            if (pi != null && alarmManager != null) {
                alarmManager.cancel(pi);
            }
            scheduledFallbackTriggerMillis = -1L;
        }
    }

    private static void handleFallbackAlarmOnWorker() {
        long ident = Binder.clearCallingIdentity();
        PowerManager.WakeLock wakeLock = null;
        try {
            Context context = resolveSystemContext();
            AlarmManager alarmManager = context != null
                    ? (AlarmManager) context.getSystemService(Context.ALARM_SERVICE) : null;
            int intervalMinutes = getFallbackSyncMinutes();
            if (intervalMinutes <= 0) {
                cancelFallbackAlarmLocked(alarmManager);
                return;
            }

            long expected = scheduledFallbackTriggerMillis;
            long baseMillis = Math.max(System.currentTimeMillis(), expected > 0L ? expected : 0L);
            if (alarmManager != null) {
                long nextTrigger = computeNextAlignedTriggerMillis(
                        baseMillis, intervalMinutes, TimeZone.getDefault());
                scheduleFallbackAlarmLocked(alarmManager, nextTrigger);
            }

            if (context == null) return;
            try {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                            "ColorOSMod:GmailFallbackSync");
                    wakeLock.setReferenceCounted(false);
                    wakeLock.acquire(FALLBACK_SYNC_WAKELOCK_TIMEOUT_MS);
                }
            } catch (Throwable ignored) {
            }

            performFallbackSync(context);
        } catch (Throwable error) {
            log("GmailPushFixHooks handleFallbackAlarm failed: " + error);
        } finally {
            if (wakeLock != null && wakeLock.isHeld()) {
                try {
                    wakeLock.release();
                } catch (Throwable ignored) {
                }
            }
            Binder.restoreCallingIdentity(ident);
        }
    }

    private static void performFallbackSync(Context context) {
        ClassLoader loader = systemClassLoader;
        if (loader == null) return;

        int[] userIds = resolveUserIds(loader);
        List<UserAccountTarget> targets = new ArrayList<>();
        Set<Integer> targetUids = new LinkedHashSet<>();

        for (int userId : userIds) {
            int gmailUid = resolveGmailUidForUser(userId);
            if (gmailUid < 0) continue;
            int before = targets.size();
            collectEnabledGmailAccounts(context, userId, targets);
            if (targets.size() > before) {
                targetUids.add(gmailUid);
            }
        }
        if (targets.isEmpty()) return;

        Object contentService = getContentService();
        if (contentService == null) return;

        fallbackSyncBypassUntilElapsedMs =
                SystemClock.elapsedRealtime() + FALLBACK_SYNC_BYPASS_WINDOW_MS;
        for (int gmailUid : targetUids) {
            restoreHansStateForGmail(loader, gmailUid, true);
        }

        for (UserAccountTarget target : targets) {
            requestFallbackGmailSync(contentService, target.account, target.userId);
        }
    }

    private static void collectEnabledGmailAccounts(
            Context context, int userId, List<UserAccountTarget> out) {
        try {
            Object contentService = getContentService();
            if (contentService == null) return;
            Object masterObj = XposedHelpers.callMethod(
                    contentService, "getMasterSyncAutomaticallyAsUser", userId);
            if (Boolean.FALSE.equals(masterObj)) return;

            Account[] accounts = getGoogleAccountsForUser(context, userId);
            if (accounts == null || accounts.length == 0) return;

            for (Account account : accounts) {
                if (account == null) continue;
                try {
                    Object autoObj = XposedHelpers.callMethod(
                            contentService, "getSyncAutomaticallyAsUser",
                            account, GMAIL_SYNC_AUTHORITY, userId);
                    if (Boolean.TRUE.equals(autoObj)) {
                        out.add(new UserAccountTarget(userId, account));
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable error) {
            log("GmailPushFixHooks collectEnabledGmailAccounts failed for user " + userId + ": " + error);
        }
    }

    private static Account[] getGoogleAccountsForUser(Context context, int userId) {
        try {
            AccountManager am = AccountManager.get(context);
            if (am == null) return null;
            try {
                UserHandle userHandle = (UserHandle) XposedHelpers.callStaticMethod(
                        UserHandle.class, "of", userId);
                Object res = XposedHelpers.callMethod(
                        am, "getAccountsByTypeAsUser", GOOGLE_ACCOUNT_TYPE, userHandle);
                if (res instanceof Account[]) return (Account[]) res;
            } catch (Throwable ignored) {
            }
            if (userId == 0) {
                return am.getAccountsByType(GOOGLE_ACCOUNT_TYPE);
            }
        } catch (Throwable error) {
            log("GmailPushFixHooks getGoogleAccountsForUser failed: " + error);
        }
        return null;
    }

    private static boolean requestFallbackGmailSync(
            Object contentService, Account account, int userId) {
        try {
            SyncRequest request = new SyncRequest.Builder()
                    .setSyncAdapter(account, GMAIL_SYNC_AUTHORITY)
                    .syncOnce()
                    .setManual(true)
                    .setExpedited(true)
                    .setIgnoreBackoff(true)
                    .setExtras(new Bundle())
                    .build();
            XposedHelpers.callMethod(contentService, "syncAsUser", request, userId, "android");
            return true;
        } catch (Throwable error) {
            log("GmailPushFixHooks fallback sync failed for user " + userId + ": " + error);
            return false;
        }
    }

    private static Object getContentService() {
        try {
            return XposedHelpers.callStaticMethod(ContentResolver.class, "getContentService");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void scheduleHansRestore(boolean toggleGmailSync) {
        ClassLoader loader = systemClassLoader;
        if (loader == null) return;
        if (!hansRestoreRunning.compareAndSet(false, true)) return;
        Thread worker = new Thread(() -> {
            long ident = Binder.clearCallingIdentity();
            try {
                Context context = resolveSystemContext();
                List<UserAccountTarget> syncTargets = toggleGmailSync ? new ArrayList<>() : null;
                for (int userId : resolveUserIds(loader)) {
                    int gmailUid = resolveGmailUidForUser(userId);
                    if (gmailUid >= 0) {
                        restoreHansStateForGmail(loader, gmailUid, toggleGmailSync);
                        if (toggleGmailSync && context != null) {
                            collectEnabledGmailAccounts(context, userId, syncTargets);
                        }
                    }
                }
                if (toggleGmailSync && syncTargets != null && !syncTargets.isEmpty()) {
                    silentlyToggleGmailSync(syncTargets);
                }
            } catch (Throwable error) {
                log("GmailPushFixHooks Hans restore failed: " + error);
            } finally {
                Binder.restoreCallingIdentity(ident);
                hansRestoreRunning.set(false);
            }
        }, "ColorOSMod-GmailHansRestore");
        worker.setDaemon(true);
        worker.start();
    }

    private static void silentlyToggleGmailSync(List<UserAccountTarget> targets) {
        Object contentService = getContentService();
        if (contentService == null || targets.isEmpty()) return;

        List<UserAccountTarget> toggledOff = new ArrayList<>(targets.size());
        try {
            for (UserAccountTarget target : targets) {
                try {
                    XposedHelpers.callMethod(
                            contentService,
                            "setSyncAutomaticallyAsUser",
                            target.account,
                            GMAIL_SYNC_AUTHORITY,
                            false,
                            target.userId);
                    toggledOff.add(target);
                } catch (Throwable error) {
                    log("GmailPushFixHooks disable Gmail sync failed for user "
                            + target.userId + ": " + error);
                }
            }
            if (toggledOff.isEmpty()) return;
            try {
                Thread.sleep(SYNC_TOGGLE_DELAY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } finally {
            for (UserAccountTarget target : toggledOff) {
                try {
                    XposedHelpers.callMethod(
                            contentService,
                            "setSyncAutomaticallyAsUser",
                            target.account,
                            GMAIL_SYNC_AUTHORITY,
                            true,
                            target.userId);
                } catch (Throwable error) {
                    log("GmailPushFixHooks re-enable Gmail sync failed for user "
                            + target.userId + ": " + error);
                }
            }
        }
    }

    private static void restoreHansStateForGmail(ClassLoader loader, int gmailUid, boolean unfreeze) {
        try {
            Class<?> sceneCls = XposedHelpers.findClassIfExists(HANS_SCENE_MANAGER_CLASS, loader);
            if (sceneCls == null) return;
            Object hsm = XposedHelpers.callStaticMethod(sceneCls, "getInstance");
            if (hsm == null) return;
            try {
                XposedHelpers.callMethod(hsm, "removedUidFromWhitelistByUsage", false, gmailUid);
            } catch (Throwable ignored) {
            }
            if (unfreeze) {
                try {
                    XposedHelpers.callMethod(hsm, "unfreezeAndTransState",
                            gmailUid, "colorosmod_gmail_fix", GMAIL_PACKAGE);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable error) {
            log("GmailPushFixHooks restoreHansState failed: " + error);
        }
    }

    private static Context resolveSystemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = XposedHelpers.callStaticMethod(at, "currentActivityThread");
            if (thread != null) {
                Object ctx = XposedHelpers.callMethod(thread, "getSystemContext");
                if (ctx instanceof Context) return (Context) ctx;
            }
        } catch (Throwable ignored) {
        }
        return XposedInit.sAppContext;
    }

    private static int[] resolveUserIds(ClassLoader loader) {
        try {
            Class<?> lsCls = XposedHelpers.findClassIfExists("com.android.server.LocalServices", loader);
            Class<?> umiCls = XposedHelpers.findClassIfExists(
                    "com.android.server.pm.UserManagerInternal", loader);
            if (lsCls != null && umiCls != null) {
                Object umi = XposedHelpers.callStaticMethod(lsCls, "getService", umiCls);
                if (umi != null) {
                    Object ids = XposedHelpers.callMethod(umi, "getUserIds");
                    if (ids instanceof int[] && ((int[]) ids).length > 0) {
                        return (int[]) ids;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return new int[]{0};
    }

    private static int resolveGmailUidForUser(int userId) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) XposedHelpers.callStaticMethod(sm, "getService", "package");
            if (binder == null) return -1;
            Class<?> stub = Class.forName("android.content.pm.IPackageManager$Stub");
            Object ipm = XposedHelpers.callStaticMethod(stub, "asInterface", binder);
            if (ipm == null) return -1;
            try {
                Object uid = XposedHelpers.callMethod(ipm, "getPackageUid", GMAIL_PACKAGE, 0L, userId);
                if (uid instanceof Number) return ((Number) uid).intValue();
            } catch (NoSuchMethodError e) {
                Object uid = XposedHelpers.callMethod(ipm, "getPackageUid", GMAIL_PACKAGE, 0, userId);
                if (uid instanceof Number) return ((Number) uid).intValue();
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static Object resolveNotProxyEnum(ClassLoader loader) {
        Object cached = notProxyResultEnum;
        if (cached != null) return cached;
        try {
            Class<?> enumCls = XposedHelpers.findClassIfExists(
                    PROXY_BROADCAST_CLASS + "$RESULT", loader);
            if (enumCls != null && enumCls.isEnum()) {
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object value = Enum.valueOf((Class<? extends Enum>) enumCls, "NOT_PROXY");
                notProxyResultEnum = value;
                return value;
            }
        } catch (Throwable error) {
            log("GmailPushFixHooks resolveNotProxyEnum failed: " + error);
        }
        return null;
    }

    private static boolean isGmailUid(ClassLoader loader, int uid) {
        if (uid < 10000) return false;
        try {
            Class<?> dbCls = XposedHelpers.findClassIfExists(HANS_DB_CONFIG_CLASS, loader);
            if (dbCls != null) {
                Object db = XposedHelpers.callStaticMethod(dbCls, "getInstance");
                if (db != null) {
                    Object hansPkg = XposedHelpers.callMethod(db, "getHansPackage", uid);
                    if (hansPkg != null) {
                        Object pkgName = XposedHelpers.callMethod(hansPkg, "getPkgName");
                        if (pkgName instanceof String) {
                            return isTargetPackage((String) pkgName);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Context ctx = resolveSystemContext();
            if (ctx != null) {
                PackageManager pm = ctx.getPackageManager();
                if (pm != null) {
                    String[] pkgs = pm.getPackagesForUid(uid);
                    if (pkgs != null) {
                        for (String pkg : pkgs) {
                            if (isTargetPackage(pkg)) return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String resolveBroadcastTargetPackage(
            Object broadcastRecord, Object resolveInfoObj, Object broadcastFilter) {
        if (resolveInfoObj instanceof ResolveInfo) {
            ActivityInfo ai = ((ResolveInfo) resolveInfoObj).activityInfo;
            if (ai != null) {
                if (ai.packageName != null) return ai.packageName;
                if (ai.applicationInfo != null && ai.applicationInfo.packageName != null) {
                    return ai.applicationInfo.packageName;
                }
            }
        }
        if (broadcastFilter != null) {
            try {
                Object pkg = XposedHelpers.getObjectField(broadcastFilter, "packageName");
                if (pkg instanceof String) return (String) pkg;
            } catch (Throwable ignored) {
            }
        }
        if (broadcastRecord != null) {
            try {
                Object intentObj = XposedHelpers.getObjectField(broadcastRecord, "intent");
                if (intentObj instanceof Intent) {
                    String pkg = resolveIntentPackage((Intent) intentObj);
                    if (pkg != null) return pkg;
                }
            } catch (Throwable ignored) {
            }
            try {
                Object compObj = XposedHelpers.getObjectField(broadcastRecord, "curComponent");
                if (compObj instanceof ComponentName) {
                    return ((ComponentName) compObj).getPackageName();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String resolveServiceTargetPackage(Object serviceRecord, Object intentObj) {
        if (serviceRecord != null) {
            try {
                Object appInfoObj = XposedHelpers.getObjectField(serviceRecord, "appInfo");
                if (appInfoObj instanceof ApplicationInfo) {
                    ApplicationInfo ai = (ApplicationInfo) appInfoObj;
                    if (ai.packageName != null) return ai.packageName;
                }
            } catch (Throwable ignored) {
            }
            try {
                Object pkg = XposedHelpers.getObjectField(serviceRecord, "packageName");
                if (pkg instanceof String) return (String) pkg;
            } catch (Throwable ignored) {
            }
        }
        if (intentObj instanceof Intent) {
            return resolveIntentPackage((Intent) intentObj);
        }
        return null;
    }

    private static String resolveIntentPackage(Intent intent) {
        if (intent == null) return null;
        String pkg = intent.getPackage();
        if (pkg != null) return pkg;
        ComponentName cn = intent.getComponent();
        return cn != null ? cn.getPackageName() : null;
    }

    private static String resolveJobSourcePackage(Object jobStatus) {
        try {
            Object pkg = XposedHelpers.callMethod(jobStatus, "getSourcePackageName");
            if (pkg instanceof String) return (String) pkg;
        } catch (Throwable ignored) {
        }
        try {
            Object cn = XposedHelpers.callMethod(jobStatus, "getServiceComponent");
            if (cn instanceof ComponentName) return ((ComponentName) cn).getPackageName();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String resolveNotificationRecordPackage(Object notificationRecord) {
        try {
            Object sbn = XposedHelpers.callMethod(notificationRecord, "getSbn");
            if (sbn instanceof StatusBarNotification) {
                return ((StatusBarNotification) sbn).getPackageName();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String findStringArg(Object[] args, int index) {
        if (args == null || index < 0 || index >= args.length) return null;
        return args[index] instanceof String ? (String) args[index] : null;
    }

    private static final class UserAccountTarget {
        final int userId;
        final Account account;

        UserAccountTarget(int userId, Account account) {
            this.userId = userId;
            this.account = account;
        }
    }
}
