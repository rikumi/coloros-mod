package com.rikumi.colorosmod.hooks;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.View;
import android.widget.Toast;
import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static com.rikumi.colorosmod.XposedInit.*;

/** ColorOS 17 clear-all: retain the native cleanup, report only after our kills complete. */
public final class RecentsClearMemoryHooks {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long EARLY_BASELINE_MAX_AGE_MS = 5000L;
    private static final long NATIVE_DISPATCH_SETTLE_MS = 650L;
    private static final long NATIVE_DISPATCH_RECHECK_MS = 150L;
    private static volatile boolean installed;
    private static volatile Batch active;
    private static volatile boolean live = true;
    private static volatile long earlyBeforeBytes = -1L;
    private static volatile long earlyBeforeAtMs = 0L;

    /** Athena 7.0.0 ignores IsShowCleanFinishToast and emits its result from o0(Bundle). */
    public static void hookAthena(XC_LoadPackage.LoadPackageParam lp) {
        if (Build.VERSION.SDK_INT < 37) return;
        try {
            Class<?> service = XposedHelpers.findClass("com.oplus.athena.client.AthenaService", lp.classLoader);
            XposedHelpers.findAndHookMethod(service, "o0", Bundle.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (!readBool(KEY_RECENTS_SWIPE_UP_KILL_ENABLED, false)) return;
                    Bundle result = (Bundle) p.args[0];
                    if (result != null && "oplus.intent.action.REQUEST_APP_CLEAN_RUNNING"
                            .equals(result.getString("action"))) p.setResult(null);
                }
            });
        } catch (Throwable error) { log("Athena clear-result toast hook unavailable: " + error); }
    }

    private static final class Batch {
        final Object owner;
        final Context context;
        final long before;
        final Set<String> targets;
        final boolean transportDriven;
        final CountDownLatch nativeRequest = new CountDownLatch(1);
        volatile boolean started;
        Batch(Object owner, Context context, Set<String> targets) {
            this(owner, context, targets, available(context), false);
        }
        Batch(Object owner, Context context, Set<String> targets, long before, boolean transportDriven) {
            this.owner = owner;
            this.context = context.getApplicationContext();
            this.targets = targets;
            this.before = before;
            this.transportDriven = transportDriven;
        }
    }

    static boolean handlesClearAll() { return installed; }

    static void hook(XC_LoadPackage.LoadPackageParam lp) {
        if (Build.VERSION.SDK_INT < 37 || !"com.android.launcher".equals(lp.processName)) return;
        live = true;
        installed = false;
        active = null;
        earlyBeforeBytes = -1L;
        earlyBeforeAtMs = 0L;

        // Always hook both unobfuscated native clear-all transports first so memory reporting
        // still works even when Launcher 17.5.5+/17.6.3 renames or removes RecentsView callbacks.
        boolean transportHooked = false;
        try {
            hookNativeRequest(XposedHelpers.findClass("android.app.ContextImpl", lp.classLoader),
                    "startService", Intent.class);
            transportHooked = true;
        } catch (Throwable error) { log("clear-all startService transport hook unavailable: " + error); }
        try {
            hookNativeRequest(XposedHelpers.findClass(
                    "com.oplus.osense.OsenseResEventClient", lp.classLoader),
                    "requestSceneAction", Bundle.class);
            transportHooked = true;
        } catch (Throwable error) { log("clear-all osense transport hook unavailable: " + error); }

        Class<?> recents = null;
        try {
            recents = XposedHelpers.findClass(
                    "com.android.quickstep.views.OplusRecentsViewImpl", lp.classLoader);
        } catch (Throwable ignored) {
            try {
                recents = XposedHelpers.findClass(
                        "com.android.quickstep.views.LauncherRecentsView", lp.classLoader);
            } catch (Throwable ignored2) { }
        }

        boolean finishHooked = false;
        if (recents != null) {
            try {
                Method finish = findClearAllFinishMethod(recents, lp.classLoader);
                if (finish != null) {
                    XposedBridge.hookMethod(finish, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            Batch batch = active;
                            if (!live || batch == null || batch.owner != p.thisObject || batch.started) return;
                            try {
                                Set<String> keep = new HashSet<>();
                                if (p.args[1] instanceof List<?> keptTasks)
                                    for (Object task : keptTasks) addTask(keep, task);
                                if (p.args[0] instanceof Set<?> keptViews)
                                    for (Object view : keptViews) addTaskView(keep, view);
                                if (p.args[2] != null) addTaskView(keep, p.args[2]);
                                batch.targets.removeAll(keep);
                                if (batch.targets.isEmpty()) { active = null; return; }
                                batch.started = true;
                                new Thread(() -> complete(batch), "ColorOSMod-ClearMemory").start();
                            } catch (Throwable error) { active = null; log("clear-all targets unavailable: " + error); }
                        }
                    });
                    finishHooked = true;
                }
            } catch (Throwable error) { log("clear-all finish hook unavailable: " + error); }

            final boolean hasFinishHook = finishHooked;
            try {
                Class<?> dismissOwner = findDismissAllOwner(recents);
                if (dismissOwner != null) {
                    XposedHelpers.findAndHookMethod(dismissOwner, "dismissAllTasks", View.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (!live) return;
                            if (hasFinishHook && active != null) { p.setResult(null); return; }
                            if (!readBool(KEY_RECENTS_SWIPE_UP_KILL_ENABLED, false)) return;
                            try {
                                Context ctx = (Context) XposedHelpers.callMethod(p.thisObject, "getContext");
                                if (ctx == null) return;
                                long before = available(ctx);
                                earlyBeforeBytes = before;
                                earlyBeforeAtMs = System.currentTimeMillis();
                                if (!hasFinishHook) return;
                                Set<String> targets = new HashSet<>();
                                int count = (Integer) XposedHelpers.callMethod(p.thisObject, "getTaskViewCount");
                                for (int i = 0; i < count; i++) {
                                    addTaskView(targets, XposedHelpers.callMethod(p.thisObject, "getTaskViewAt", i));
                                }
                                if (targets.isEmpty()) return;
                                Batch batch = new Batch(p.thisObject, ctx, targets, before, false);
                                active = batch;
                                MAIN.postDelayed(() -> {
                                    if (active == batch && !batch.started) active = null;
                                }, 5000L); // a cancelled dismissal must not leave a pending batch
                            } catch (Throwable error) { active = null; log("clear-all memory baseline failed: " + error); }
                        }
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            Batch batch = active;
                            if (p.hasThrowable() && batch != null && batch.owner == p.thisObject) active = null;
                        }
                    });
                }
            } catch (Throwable error) { log("clear-all dismiss hook unavailable: " + error); }
        }

        installed = finishHooked && transportHooked;
        if (transportHooked) {
            log("HOOK OK RecentsClearMemoryHooks (finishHooked=" + finishHooked + ")");
        }
    }

    private static Class<?> findDismissAllOwner(Class<?> start) {
        for (Class<?> c = start; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                c.getDeclaredMethod("dismissAllTasks", View.class);
                return c;
            } catch (NoSuchMethodException ignored) { }
        }
        return null;
    }

    private static Method findClearAllFinishMethod(Class<?> recents, ClassLoader loader) {
        try {
            Class<?> taskView = XposedHelpers.findClass(
                    "com.android.quickstep.views.OplusTaskViewImpl", loader);
            for (Class<?> c = recents; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    return c.getDeclaredMethod("onClearAllAnimationFinished", Set.class, List.class, taskView);
                } catch (NoSuchMethodException ignored) { }
            }
        } catch (Throwable ignored) { }
        for (Class<?> c = recents; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!"onClearAllAnimationFinished".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 3 && Set.class.isAssignableFrom(p[0]) && List.class.isAssignableFrom(p[1])) {
                    return m;
                }
            }
        }
        return null;
    }

    private static void addTask(Set<String> targets, Object task) {
        if (task == null) return;
        try {
            Object key = XposedHelpers.getObjectField(task, "key");
            if (key != null) { addKey(targets, key); return; }
        } catch (Throwable ignored) { }
        for (Class<?> c = task.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType().getName().endsWith("TaskKey") || f.getType().getName().contains("$TaskKey")) {
                    try {
                        f.setAccessible(true);
                        Object key = f.get(task);
                        if (key != null) { addKey(targets, key); return; }
                    } catch (Throwable ignored) { }
                }
            }
        }
    }

    private static void addTaskView(Set<String> targets, Object view) {
        if (view == null) return;
        // This includes both halves of grouped cards and embedded tasks on 17.3.12+.
        try {
            Object keys = XposedHelpers.callMethod(view, "getAllTaskKeysIncluded");
            if (keys instanceof List<?> list && !list.isEmpty()) {
                for (Object key : list) addKey(targets, key);
                return;
            }
        } catch (Throwable ignored) { }
        try { addTask(targets, XposedHelpers.callMethod(view, "getTask")); }
        catch (Throwable ignored) { }
    }

    private static void addKey(Set<String> targets, Object key) {
        if (key == null) return;
        String pkg = null;
        int user = -1;
        try { pkg = (String) XposedHelpers.callMethod(key, "getPackageName"); }
        catch (Throwable ignored) { }
        if (pkg == null || pkg.isEmpty()) {
            try { pkg = (String) XposedHelpers.callMethod(key, "e"); }
            catch (Throwable ignored) { }
        }
        if (pkg == null || pkg.isEmpty()) {
            for (Class<?> c = key.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    try {
                        f.setAccessible(true);
                        Object v = f.get(key);
                        if (v instanceof Intent intent) {
                            if (intent.getPackage() != null && !intent.getPackage().isEmpty()) {
                                pkg = intent.getPackage();
                                break;
                            }
                        }
                    } catch (Throwable ignored) { }
                }
                if (pkg != null && !pkg.isEmpty()) break;
            }
        }
        try { user = XposedHelpers.getIntField(key, "userId"); }
        catch (Throwable ignored) { }
        if (user < 0) {
            try { user = XposedHelpers.getIntField(key, "q"); }
            catch (Throwable ignored) { }
        }
        if (user < 0) {
            try {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b(?:user|userId|u)=(-?\\d+)\\b")
                        .matcher(String.valueOf(key));
                if (m.find()) user = Integer.parseInt(m.group(1));
            } catch (Throwable ignored) { }
        }
        if (pkg != null && !pkg.isEmpty() && user >= 0) targets.add(user + ":" + pkg);
    }

    private static void hookNativeRequest(Class<?> type, String name, Class<?> argument) {
        XposedHelpers.findAndHookMethod(type, name, argument, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!live) return;
                Bundle params;
                Intent intent = p.args[0] instanceof Intent ? new Intent((Intent) p.args[0]) : null;
                Bundle request = p.args[0] instanceof Bundle ? new Bundle((Bundle) p.args[0]) : null;
                if (intent != null) {
                    if (!"com.oplus.athena".equals(intent.getPackage())
                            || !"oplus.intent.action.REQUEST_APP_CLEAN_RUNNING".equals(intent.getAction())) return;
                    params = intent.getExtras();
                } else {
                    if (request == null || !"SCENE_SPECIAL_REQUEST".equals(request.getString("action"))
                            || !"clean".equals(request.getString("policy"))) return;
                    Bundle original = request.getBundle("clear_params");
                    params = original == null ? null : new Bundle(original);
                }
                if (params == null || !params.getBoolean("clear_task")) return;
                String caller = params.getString("caller_package");
                if (caller != null && !"com.oplus.recents".equals(caller)
                        && !"com.android.launcher".equals(caller)) return;

                Batch batch = active;
                if (batch != null && batch.started && !batch.transportDriven) {
                    if (!params.getBoolean("IsShowCleanFinishToast")) return;
                    disableNativeFinishToast(p, intent, request, params);
                    p.setObjectExtra("colorosmod_clear_memory_batch", batch);
                    return;
                }

                // Fallback path for Launcher 17.5.5+/17.6.3 when onClearAllAnimationFinished is absent:
                // drive memory measurement directly from the unobfuscated clear-all transport request.
                if (installed || !readBool(KEY_RECENTS_SWIPE_UP_KILL_ENABLED, false)) return;
                if (batch != null && batch.started) return;
                Context ctx = resolveContext(p.thisObject);
                if (ctx == null) return;
                try {
                    long now = System.currentTimeMillis();
                    long before = (earlyBeforeBytes >= 0 && now - earlyBeforeAtMs <= EARLY_BASELINE_MAX_AGE_MS)
                            ? earlyBeforeBytes : available(ctx);
                    earlyBeforeAtMs = 0L;
                    Batch transportBatch = new Batch(p.thisObject, ctx, null, before, true);
                    transportBatch.started = true;
                    active = transportBatch;
                    if (params.getBoolean("IsShowCleanFinishToast")) {
                        disableNativeFinishToast(p, intent, request, params);
                    }
                    p.setObjectExtra("colorosmod_clear_memory_batch", transportBatch);
                } catch (Throwable error) {
                    log("clear-all transport baseline failed: " + error);
                }
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object batchObj = p.getObjectExtra("colorosmod_clear_memory_batch");
                if (!(batchObj instanceof Batch submitted)) return;
                if (p.hasThrowable()) {
                    if (submitted.transportDriven && active == submitted) active = null;
                    return;
                }
                submitted.nativeRequest.countDown();
                if (submitted.transportDriven) {
                    new Thread(() -> complete(submitted), "ColorOSMod-ClearMemory").start();
                }
            }
        });
    }

    private static void disableNativeFinishToast(
            XC_MethodHook.MethodHookParam p, Intent intent, Bundle request, Bundle params) {
        if (intent != null) {
            intent.putExtra("IsShowCleanFinishToast", false);
            p.args[0] = intent;
        } else {
            params.putBoolean("IsShowCleanFinishToast", false);
            request.putBundle("clear_params", params);
            p.args[0] = request;
        }
    }

    private static Context resolveContext(Object host) {
        if (host instanceof Context ctx) return ctx;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context ctx) return ctx;
        } catch (Throwable ignored) { }
        return null;
    }

    private static long available(Context context) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) throw new IllegalStateException("ActivityManager unavailable");
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(info);
        return info.availMem;
    }

    private static void complete(Batch batch) {
        try {
            ActivityManager am = (ActivityManager) batch.context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) throw new IllegalStateException("ActivityManager unavailable");
            if (batch.transportDriven) {
                // Allow Athena/system_server to enqueue every unlocked task removal before waiting.
                Thread.sleep(NATIVE_DISPATCH_SETTLE_MS);
                try { am.killBackgroundProcesses("cmwait:"); }
                catch (Throwable error) { log("clear-all transport wait #1 warning: " + error); }
                Thread.sleep(NATIVE_DISPATCH_RECHECK_MS);
                try { am.killBackgroundProcesses("cmwait:"); }
                catch (Throwable error) { log("clear-all transport wait #2 warning: " + error); }
            } else {
                for (String target : batch.targets) am.killBackgroundProcesses("cmpkg:" + target);
                // This call runs on our worker, never the Launcher/UI thread. The service
                // waits for all registered kill workers, including kernel process exits.
                am.killBackgroundProcesses("cmwait:");
                if (!batch.nativeRequest.await(10, TimeUnit.SECONDS))
                    throw new IllegalStateException("Native clear-all request did not complete");
            }
            long released = Math.max(0L, available(batch.context) - batch.before);
            MAIN.post(() -> {
                if (!live || active != batch) return; // discard an older click/reloaded process
                active = null;
                try { showResult(batch.context, released); }
                catch (Throwable error) { log("clear-all memory result unavailable: " + error); }
            });
        } catch (Throwable error) {
            if (active == batch) active = null;
            log("clear-all completion failed; no success memory result: " + error);
        }
    }

    private static void showResult(Context context, long bytes) throws Exception {
        String message = formatAthenaResult(context, bytes);
        if (message == null) {
            String size = Formatter.formatFileSize(context, bytes);
            message = bytes < 5L * 1024 * 1024 ? "手机已处于最佳状态" : "已释放 " + size + " 内存";
        }
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }

    private static String formatAthenaResult(Context context, long bytes) {
        try {
            // Reuse the installed cleaning service's translations instead of adding UI copy.
            Context athena = context.createPackageContext("com.oplus.athena", 0);
            boolean empty = bytes < 5L * 1024 * 1024;
            String[] names = empty
                    ? new String[]{"memory_clean_empty_tips"}
                    : new String[]{"memery_clean_result", "memory_clean_result"};
            int id = 0;
            for (String resource : names) {
                id = athena.getResources().getIdentifier(resource, "string", "com.oplus.athena");
                if (id != 0) break;
            }
            if (id == 0) return null;
            String message = athena.getString(id);
            if (!empty) message = String.format(message, Formatter.formatFileSize(athena, bytes));
            return message;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isBusy() { return active != null; }
    static void cleanup() { live = false; active = null; earlyBeforeAtMs = 0L; }
    private RecentsClearMemoryHooks() {}
}
