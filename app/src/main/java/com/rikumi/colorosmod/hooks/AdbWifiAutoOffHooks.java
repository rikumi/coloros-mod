package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBoolCached;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Message;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;

import com.rikumi.colorosmod.XposedInit;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;

import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.Set;

/**
 * Automatically turns off wireless debugging (Settings.Global.adb_wifi_enabled = 0) after the
 * screen has been off with no active wireless ADB client for {@link #IDLE_AUTO_OFF_DELAY_MS},
 * preventing AdbMulticastLock-comm from draining battery overnight when wireless ADB is forgotten.
 */
public final class AdbWifiAutoOffHooks {
    public static final String KEY = "battery_opt_adb_wifi_auto_off_enabled";

    private static final String SETTING_ADB_WIFI_ENABLED = "adb_wifi_enabled";
    private static final String ACTION_AUTO_OFF_ALARM =
            "com.rikumi.colorosmod.action.ADB_WIFI_AUTO_OFF";
    private static final int ALARM_REQUEST_CODE = 0x41444257;
    private static final long IDLE_AUTO_OFF_DELAY_MS = 5L * 60L * 1000L;
    private static final long ACTIVE_RECHECK_DELAY_MS = 15L * 60L * 1000L;
    private static final long CONTEXT_RETRY_DELAY_MS = 5_000L;

    private static final String ADB_DEBUGGING_MANAGER_CLASS =
            "com.android.server.adb.AdbDebuggingManager";
    private static final String ADB_DEBUGGING_HANDLER_CLASS =
            "com.android.server.adb.AdbDebuggingManager$AdbDebuggingHandler";

    private static final Object LOCK = new Object();

    private static volatile boolean hooksInstalled;
    private static volatile ClassLoader systemClassLoader;
    private static volatile WeakReference<Object> debuggingManagerRef;
    private static volatile WeakReference<Context> capturedContextRef;

    private static volatile int msgWifiDeviceConnected = -1;
    private static volatile int msgWifiDeviceDisconnected = -1;
    private static volatile int msgAdbdWifiEnable = -1;
    private static volatile int msgAdbdWifiDisable = -1;
    private static volatile int msgAdbdSocketConnected = -1;
    private static volatile int msgAdbdSocketDisconnected = -1;

    private static HandlerThread workerThread;
    private static Handler workerHandler;
    private static BroadcastReceiver eventReceiver;
    private static ContentObserver settingObserver;
    private static PendingIntent alarmPendingIntent;
    private static Context registeredContext;
    private static long scheduledAlarmElapsedMs = -1L;
    private static boolean scheduledIsRecheck = false;

    private static final Runnable retryEvaluateRunnable =
            () -> evaluateOnWorker("retry", false);

    private AdbWifiAutoOffHooks() {}

    public static boolean isEnabled() {
        return readBoolCached(KEY, false);
    }

    public static void hook(ClassLoader classLoader) {
        systemClassLoader = classLoader;
        if (hooksInstalled) {
            onSettingsChanged();
            return;
        }
        hooksInstalled = true;
        try {
            Class<?> managerClass = XposedHelpers.findClass(ADB_DEBUGGING_MANAGER_CLASS, classLoader);
            XposedBridge.hookAllConstructors(managerClass, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    captureDebuggingManager(param.thisObject);
                    if (isEnabled()) {
                        postEvaluate("manager_ctor");
                    }
                }
            });
            log("HOOK OK AdbDebuggingManager constructors (adb_wifi auto-off)");
        } catch (Throwable t) {
            log("HOOK WARN AdbDebuggingManager constructors failed: " + t);
        }

        try {
            Class<?> handlerClass = XposedHelpers.findClass(ADB_DEBUGGING_HANDLER_CLASS, classLoader);
            msgWifiDeviceConnected = readStaticInt(handlerClass, "MSG_WIFI_DEVICE_CONNECTED", -1);
            msgWifiDeviceDisconnected = readStaticInt(handlerClass, "MSG_WIFI_DEVICE_DISCONNECTED", -1);
            msgAdbdWifiEnable = readStaticInt(handlerClass, "MSG_ADBDWIFI_ENABLE", -1);
            msgAdbdWifiDisable = readStaticInt(handlerClass, "MSG_ADBDWIFI_DISABLE", -1);
            msgAdbdSocketConnected = readStaticInt(handlerClass, "MSG_ADBD_SOCKET_CONNECTED", -1);
            msgAdbdSocketDisconnected = readStaticInt(handlerClass, "MSG_ADBD_SOCKET_DISCONNECTED", -1);

            XposedHelpers.findAndHookMethod(
                    handlerClass,
                    "handleMessage",
                    Message.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (debuggingManagerRef == null || debuggingManagerRef.get() == null) {
                                try {
                                    Object outer = XposedHelpers.getObjectField(param.thisObject, "this$0");
                                    if (outer != null) captureDebuggingManager(outer);
                                } catch (Throwable ignored) {
                                }
                            }
                            if (!isEnabled()) return;
                            Message msg = (Message) param.args[0];
                            if (msg == null) return;
                            int what = msg.what;
                            if (what == msgWifiDeviceConnected
                                    || what == msgWifiDeviceDisconnected
                                    || what == msgAdbdWifiEnable
                                    || what == msgAdbdWifiDisable
                                    || what == msgAdbdSocketConnected
                                    || what == msgAdbdSocketDisconnected) {
                                postEvaluate("adb_msg_" + what);
                            }
                        }
                    });
            log("HOOK OK AdbDebuggingHandler#handleMessage (adb_wifi auto-off)");
        } catch (Throwable t) {
            log("HOOK WARN AdbDebuggingHandler#handleMessage failed: " + t);
        }

        onSettingsChanged();
    }

    public static void onSettingsChanged() {
        if (!hooksInstalled) return;
        postEvaluate("settings_changed");
    }

    public static void cleanupForHotReload() {
        synchronized (LOCK) {
            Context ctx = registeredContext != null ? registeredContext : resolveSystemContext();
            AlarmManager am = ctx != null
                    ? (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE) : null;
            cancelAlarmLocked(am);
            unregisterListenersLocked();
            if (workerHandler != null) {
                workerHandler.removeCallbacksAndMessages(null);
                workerHandler = null;
            }
            if (workerThread != null) {
                try {
                    workerThread.quitSafely();
                } catch (Throwable ignored) {
                }
                workerThread = null;
            }
            alarmPendingIntent = null;
            debuggingManagerRef = null;
            capturedContextRef = null;
            systemClassLoader = null;
            hooksInstalled = false;
        }
    }

    private static int readStaticInt(Class<?> cls, String fieldName, int fallback) {
        try {
            java.lang.reflect.Field f = cls.getDeclaredField(fieldName);
            f.setAccessible(true);
            return f.getInt(null);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static void captureDebuggingManager(Object manager) {
        if (manager == null) return;
        debuggingManagerRef = new WeakReference<>(manager);
        try {
            Object ctx = XposedHelpers.getObjectField(manager, "mContext");
            if (ctx instanceof Context) {
                capturedContextRef = new WeakReference<>((Context) ctx);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Handler ensureWorkerHandlerLocked() {
        if (workerHandler == null) {
            HandlerThread thread = new HandlerThread("colorosmod-adbwifi-autooff");
            thread.start();
            workerThread = thread;
            workerHandler = new Handler(thread.getLooper());
        }
        return workerHandler;
    }

    private static void postEvaluate(String reason) {
        synchronized (LOCK) {
            Handler h = ensureWorkerHandlerLocked();
            h.post(() -> evaluateOnWorker(reason, false));
        }
    }

    private static void evaluateOnWorker(String reason, boolean fromAlarm) {
        synchronized (LOCK) {
            if (workerHandler != null) {
                workerHandler.removeCallbacks(retryEvaluateRunnable);
            }
            boolean enabled = isEnabled();
            Context context = resolveSystemContext();
            AlarmManager am = context != null
                    ? (AlarmManager) context.getSystemService(Context.ALARM_SERVICE) : null;

            if (!enabled) {
                cancelAlarmLocked(am);
                unregisterListenersLocked();
                return;
            }

            if (context == null || am == null) {
                Handler h = ensureWorkerHandlerLocked();
                h.postDelayed(retryEvaluateRunnable, CONTEXT_RETRY_DELAY_MS);
                return;
            }

            ensureListenersRegisteredLocked(context);

            if (!isAdbWifiEnabled(context)) {
                cancelAlarmLocked(am);
                return;
            }

            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm == null || pm.isInteractive()) {
                cancelAlarmLocked(am);
                return;
            }

            boolean hasClient = hasActiveWifiAdbClient();
            if (hasClient) {
                if (fromAlarm || scheduledAlarmElapsedMs < 0L || !scheduledIsRecheck) {
                    scheduleAlarmLocked(context, am, ACTIVE_RECHECK_DELAY_MS, true);
                }
                return;
            }

            if (fromAlarm && !scheduledIsRecheck) {
                cancelAlarmLocked(am);
                disableAdbWifi(context, reason);
                return;
            }

            if (scheduledAlarmElapsedMs < 0L || scheduledIsRecheck) {
                scheduleAlarmLocked(context, am, IDLE_AUTO_OFF_DELAY_MS, false);
            }
        }
    }

    private static void ensureListenersRegisteredLocked(Context context) {
        if (eventReceiver != null && settingObserver != null) return;
        Handler h = ensureWorkerHandlerLocked();

        if (eventReceiver == null) {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (intent == null) return;
                    String action = intent.getAction();
                    if (ACTION_AUTO_OFF_ALARM.equals(action)) {
                        evaluateOnWorker("alarm", true);
                    } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                        evaluateOnWorker("screen_off", false);
                    } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                        evaluateOnWorker("screen_on", false);
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(ACTION_AUTO_OFF_ALARM);
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    context.registerReceiver(receiver, filter, null, h, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    context.registerReceiver(receiver, filter, null, h);
                }
                eventReceiver = receiver;
                registeredContext = context;
            } catch (Throwable t) {
                log("adb_wifi auto-off registerReceiver failed: " + t);
            }
        }

        if (settingObserver == null) {
            ContentObserver observer = new ContentObserver(h) {
                @Override
                public void onChange(boolean selfChange) {
                    evaluateOnWorker("setting_changed", false);
                }
            };
            try {
                context.getContentResolver().registerContentObserver(
                        Settings.Global.getUriFor(SETTING_ADB_WIFI_ENABLED),
                        false,
                        observer);
                settingObserver = observer;
                registeredContext = context;
            } catch (Throwable t) {
                log("adb_wifi auto-off registerContentObserver failed: " + t);
            }
        }
    }

    private static void unregisterListenersLocked() {
        Context ctx = registeredContext;
        if (ctx != null && eventReceiver != null) {
            try {
                ctx.unregisterReceiver(eventReceiver);
            } catch (Throwable ignored) {
            }
        }
        eventReceiver = null;
        if (ctx != null && settingObserver != null) {
            try {
                ctx.getContentResolver().unregisterContentObserver(settingObserver);
            } catch (Throwable ignored) {
            }
        }
        settingObserver = null;
        registeredContext = null;
    }

    private static PendingIntent ensureAlarmPendingIntentLocked(Context context) {
        if (alarmPendingIntent == null) {
            Intent intent = new Intent(ACTION_AUTO_OFF_ALARM).setPackage(context.getPackageName());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            alarmPendingIntent = PendingIntent.getBroadcast(
                    context, ALARM_REQUEST_CODE, intent, flags);
        }
        return alarmPendingIntent;
    }

    private static void scheduleAlarmLocked(
            Context context,
            AlarmManager am,
            long delayMs,
            boolean isRecheck) {
        PendingIntent pi = ensureAlarmPendingIntentLocked(context);
        if (pi == null) return;
        long triggerAt = SystemClock.elapsedRealtime() + delayMs;
        long token = Binder.clearCallingIdentity();
        try {
            am.cancel(pi);
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            scheduledAlarmElapsedMs = triggerAt;
            scheduledIsRecheck = isRecheck;
        } catch (Throwable t) {
            log("adb_wifi auto-off scheduleAlarm failed: " + t);
            scheduledAlarmElapsedMs = -1L;
            scheduledIsRecheck = false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static void cancelAlarmLocked(AlarmManager am) {
        if (am != null && alarmPendingIntent != null) {
            long token = Binder.clearCallingIdentity();
            try {
                am.cancel(alarmPendingIntent);
            } catch (Throwable ignored) {
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
        scheduledAlarmElapsedMs = -1L;
        scheduledIsRecheck = false;
    }

    private static boolean isAdbWifiEnabled(Context context) {
        try {
            return Settings.Global.getInt(context.getContentResolver(), SETTING_ADB_WIFI_ENABLED, 0) == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void disableAdbWifi(Context context, String reason) {
        long token = Binder.clearCallingIdentity();
        try {
            ContentResolver cr = context.getContentResolver();
            if (Settings.Global.getInt(cr, SETTING_ADB_WIFI_ENABLED, 0) == 1) {
                Settings.Global.putInt(cr, SETTING_ADB_WIFI_ENABLED, 0);
                log("adb_wifi auto-off: disabled wireless debugging (" + reason + ")");
            }
        } catch (Throwable t) {
            log("adb_wifi auto-off: disable failed: " + t);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static Object resolveDebuggingManager() {
        WeakReference<Object> ref = debuggingManagerRef;
        Object mgr = ref != null ? ref.get() : null;
        if (mgr != null) return mgr;
        try {
            ClassLoader cl = systemClassLoader != null
                    ? systemClassLoader : ClassLoader.getSystemClassLoader();
            Class<?> sm = XposedHelpers.findClass("android.os.ServiceManager", cl);
            Object adbService = XposedHelpers.callStaticMethod(sm, "getService", "adb");
            if (adbService != null) {
                Object dm = XposedHelpers.getObjectField(adbService, "mDebuggingManager");
                if (dm != null) {
                    captureDebuggingManager(dm);
                    return dm;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean hasActiveWifiAdbClient() {
        Object mgr = resolveDebuggingManager();
        if (mgr != null) {
            try {
                Object keys = XposedHelpers.getObjectField(mgr, "mWifiConnectedKeys");
                if (keys instanceof Set<?> && !((Set<?>) keys).isEmpty()) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            try {
                Object portObj = XposedHelpers.callMethod(mgr, "getAdbWirelessPort");
                if (portObj instanceof Integer) {
                    int port = (Integer) portObj;
                    if (port > 0 && hasEstablishedTcpOnLocalPort(port)) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static boolean hasEstablishedTcpOnLocalPort(int port) {
        String hexPort = String.format(Locale.US, ":%04X", port & 0xFFFF);
        return procNetHasEstablished("/proc/net/tcp6", hexPort)
                || procNetHasEstablished("/proc/net/tcp", hexPort);
    }

    private static boolean procNetHasEstablished(String path, String hexPortSuffix) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line = br.readLine(); // skip header
            while ((line = br.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                String[] parts = trimmed.split("\\s+");
                if (parts.length < 4) continue;
                // parts[1] is local_address (IP:PORT hex), parts[3] is state ("01" = ESTABLISHED)
                if ("01".equals(parts[3]) && parts[1].endsWith(hexPortSuffix)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Context resolveSystemContext() {
        WeakReference<Context> ref = capturedContextRef;
        Context ctx = ref != null ? ref.get() : null;
        if (ctx != null) return ctx;
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Object thread = XposedHelpers.callStaticMethod(atClass, "currentActivityThread");
            if (thread != null) {
                Object sysCtx = XposedHelpers.callMethod(thread, "getSystemContext");
                if (sysCtx instanceof Context) {
                    capturedContextRef = new WeakReference<>((Context) sysCtx);
                    return (Context) sysCtx;
                }
            }
        } catch (Throwable ignored) {
        }
        return XposedInit.sAppContext;
    }
}
