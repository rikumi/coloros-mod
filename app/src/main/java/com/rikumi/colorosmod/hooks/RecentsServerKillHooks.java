package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Binder;
import android.os.Process;
import android.os.SystemClock;

import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Handles recents swipe-up / clear-all process termination inside {@code system_server}
 * using unobfuscated AOSP WM/AM entry points ({@code ActivityTaskManagerService#removeTask},
 * {@code ActivityTaskSupervisor#removeTaskById}, and {@code RecentTasks#remove}) so it stays
 * resilient across R8-obfuscated ColorOS 17 Launcher updates.
 */
final class RecentsServerKillHooks {
    private static final long CLEAN_WINDOW_MS = 3000L;
    private static final long DEDUP_WINDOW_MS = 600L;
    private static final long CLEAR_ALL_SETTLE_MS = 350L;
    private static final long SINGLE_KILL_DELAY_MS = 300L;

    enum KillAction {
        NONE,
        FORCE_STOP_PACKAGE,
        FORCE_STOP_WITH_SUBSIDIARIES,
        KILL_TASK_PROCESS,
        DEFERRED_CLEAR_ALL_CHECK
    }

    private static final class PendingRemoval {
        final Object atms;
        final Object ams;
        final Context context;
        final int taskId;
        final int userId;
        final String pkg;
        final KillAction action;
        final List<Integer> extraTaskIds;
        final Set<Integer> capturedPids;

        PendingRemoval(
                Object atms,
                Object ams,
                Context context,
                int taskId,
                int userId,
                String pkg,
                KillAction action,
                List<Integer> extraTaskIds,
                Set<Integer> capturedPids) {
            this.atms = atms;
            this.ams = ams;
            this.context = context;
            this.taskId = taskId;
            this.userId = userId;
            this.pkg = pkg;
            this.action = action;
            this.extraTaskIds = extraTaskIds;
            this.capturedPids = capturedPids;
        }
    }

    private static final Set<String> PROTECTED_PACKAGES = Collections.unmodifiableSet(
            new HashSet<>(java.util.Arrays.asList(
                    "android",
                    "com.android.systemui",
                    "com.android.launcher",
                    "com.oplus.athena",
                    "com.rikumi.colorosmod",
                    "com.android.phone",
                    "com.android.providers.settings")));

    private static volatile Object sAms;
    private static volatile Object sAtms;
    private static volatile int sLauncherUid = -1;
    private static volatile int sAthenaUid = -1;
    private static volatile long sCleanWindowUntilMs = 0L;
    private static volatile boolean sCleanWindowClearAll = false;

    private static final ThreadLocal<Boolean> sHandlingRemove = new ThreadLocal<>();
    private static final ThreadLocal<Integer> sInRecentTasksAdd = new ThreadLocal<>();
    private static final Map<String, Long> sRecentForceStops = new ConcurrentHashMap<>();
    private static final Map<Integer, Long> sRecentTaskKills = new ConcurrentHashMap<>();

    private RecentsServerKillHooks() {}

    static void attachAms(Object ams) {
        if (ams != null) sAms = ams;
    }

    static void noteLauncherCleanSignal(boolean clearAll) {
        long until = SystemClock.uptimeMillis() + CLEAN_WINDOW_MS;
        sCleanWindowClearAll = clearAll;
        sCleanWindowUntilMs = until;
    }

    static boolean markForceStopScheduled(int userId, String pkg) {
        if (pkg == null || pkg.isEmpty() || userId < 0) return false;
        long now = SystemClock.uptimeMillis();
        String key = userId + ":" + pkg;
        Long prev = sRecentForceStops.get(key);
        if (prev != null && now - prev < DEDUP_WINDOW_MS) {
            return false;
        }
        sRecentForceStops.put(key, now);
        if (sRecentForceStops.size() > 64) {
            pruneOldEntries(sRecentForceStops, now);
        }
        return true;
    }

    static boolean markTaskKillScheduled(int taskId) {
        if (taskId < 0) return false;
        long now = SystemClock.uptimeMillis();
        Long prev = sRecentTaskKills.get(taskId);
        if (prev != null && now - prev < DEDUP_WINDOW_MS) {
            return false;
        }
        sRecentTaskKills.put(taskId, now);
        if (sRecentTaskKills.size() > 64) {
            pruneOldEntries(sRecentTaskKills, now);
        }
        return true;
    }

    private static <K> void pruneOldEntries(Map<K, Long> map, long now) {
        for (Map.Entry<K, Long> entry : map.entrySet()) {
            if (now - entry.getValue() > DEDUP_WINDOW_MS * 4) {
                map.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    static boolean removeTaskDirectly(Object ams, int taskId) {
        Object atms = resolveAtms(ams);
        if (atms == null || taskId < 0) return false;
        long ident = Binder.clearCallingIdentity();
        Boolean prev = sHandlingRemove.get();
        sHandlingRemove.set(Boolean.TRUE);
        try {
            Object res = XposedHelpers.callMethod(atms, "removeTask", taskId);
            return Boolean.TRUE.equals(res);
        } catch (Throwable t) {
            log("!!! recents_swipe_up_kill removeTaskDirectly " + taskId + " failed: " + t);
            return false;
        } finally {
            if (prev == null) sHandlingRemove.remove();
            else sHandlingRemove.set(prev);
            Binder.restoreCallingIdentity(ident);
        }
    }

    static boolean isProtectedPackage(String pkg) {
        return pkg == null || pkg.isEmpty() || PROTECTED_PACKAGES.contains(pkg);
    }

    static boolean isCallerAuthorized(int callingUid, int launcherUid, int athenaUid, boolean inCleanWindow) {
        if (launcherUid >= 0 && callingUid == launcherUid) return true;
        if (!inCleanWindow) return false;
        return callingUid == Process.SYSTEM_UID || (athenaUid >= 0 && callingUid == athenaUid);
    }

    static boolean isIgnoredReason(String reason) {
        if (reason == null || reason.isEmpty()) return false;
        return "finish-and-remove-task".equals(reason)
                || "cleanup-disabled-package".equals(reason)
                || reason.startsWith("remove-task-by-package");
    }

    static KillAction decide(
            boolean killEnabled,
            boolean subsidiaryEnabled,
            boolean clearAllMode,
            Boolean isMainTask,
            boolean hasOtherTasksOfSamePkg) {
        if (!killEnabled && !subsidiaryEnabled) return KillAction.NONE;
        if (clearAllMode) {
            return killEnabled ? KillAction.DEFERRED_CLEAR_ALL_CHECK : KillAction.NONE;
        }
        if (subsidiaryEnabled && Boolean.TRUE.equals(isMainTask) && hasOtherTasksOfSamePkg) {
            return KillAction.FORCE_STOP_WITH_SUBSIDIARIES;
        }
        if (killEnabled && Boolean.FALSE.equals(isMainTask)) {
            return KillAction.KILL_TASK_PROCESS;
        }
        if (killEnabled && !hasOtherTasksOfSamePkg) {
            return KillAction.FORCE_STOP_PACKAGE;
        }
        return KillAction.NONE;
    }

    static void hook(final XC_LoadPackage.LoadPackageParam lpparam) {
        int hooked = 0;

        // 1) Primary AIDL entry: ActivityTaskManagerService#removeTask(int)
        try {
            Class<?> atmsCls = XposedHelpers.findClass(
                    "com.android.server.wm.ActivityTaskManagerService", lpparam.classLoader);
            XposedHelpers.findAndHookMethod(atmsCls, "removeTask", int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(sHandlingRemove.get())) return;
                    Object atms = param.thisObject;
                    sAtms = atms;
                    if (!(param.args[0] instanceof Integer taskId)) return;
                    PendingRemoval pending = prepareRemovalByTaskId(atms, taskId, null);
                    if (pending != null) {
                        param.setObjectExtra("cm_pending_removal", pending);
                        sHandlingRemove.set(Boolean.TRUE);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object extra = param.getObjectExtra("cm_pending_removal");
                    if (!(extra instanceof PendingRemoval pending)) return;
                    sHandlingRemove.remove();
                    if (!param.hasThrowable() && !Boolean.FALSE.equals(param.getResult())) {
                        dispatchRemoval(pending);
                    }
                }
            });
            hooked++;
        } catch (Throwable t) {
            log("HOOK FAIL ATMS#removeTask (recents swipe up kill): " + t);
        }

        // 2) Internal supervisor entry: ActivityTaskSupervisor#removeTaskById(taskId, kill, removeFromRecents, reason, ...)
        try {
            Class<?> supervisorCls = XposedHelpers.findClass(
                    "com.android.server.wm.ActivityTaskSupervisor", lpparam.classLoader);
            if (!XposedBridge.hookAllMethods(supervisorCls, "removeTaskById", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(sHandlingRemove.get())) return;
                    if (param.args.length < 3 || !(param.args[0] instanceof Integer taskId)) return;
                    if (!Boolean.TRUE.equals(param.args[2])) return; // removeFromRecents must be true
                    String reason = param.args.length >= 4 && param.args[3] instanceof String s ? s : null;
                    Object atms = readField(param.thisObject, "mService");
                    if (atms == null) atms = sAtms;
                    if (atms == null) return;
                    sAtms = atms;
                    PendingRemoval pending = prepareRemovalByTaskId(atms, taskId, reason);
                    if (pending != null) {
                        param.setObjectExtra("cm_pending_removal", pending);
                        sHandlingRemove.set(Boolean.TRUE);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object extra = param.getObjectExtra("cm_pending_removal");
                    if (!(extra instanceof PendingRemoval pending)) return;
                    sHandlingRemove.remove();
                    if (!param.hasThrowable() && !Boolean.FALSE.equals(param.getResult())) {
                        dispatchRemoval(pending);
                    }
                }
            }).isEmpty()) {
                hooked++;
            }
        } catch (Throwable t) {
            log("HOOK FAIL ActivityTaskSupervisor#removeTaskById (recents swipe up kill): " + t);
        }

        // 3) Fallback entry: RecentTasks#remove(Task) for any Oplus-specific direct removal path
        try {
            Class<?> recentTasksCls = XposedHelpers.findClass(
                    "com.android.server.wm.RecentTasks", lpparam.classLoader);
            Class<?> taskCls = XposedHelpers.findClass(
                    "com.android.server.wm.Task", lpparam.classLoader);
            XposedBridge.hookAllMethods(recentTasksCls, "add", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Integer depth = sInRecentTasksAdd.get();
                    sInRecentTasksAdd.set(depth == null ? 1 : depth + 1);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Integer depth = sInRecentTasksAdd.get();
                    if (depth == null || depth <= 1) sInRecentTasksAdd.remove();
                    else sInRecentTasksAdd.set(depth - 1);
                }
            });
            XposedHelpers.findAndHookMethod(recentTasksCls, "remove", taskCls, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(sHandlingRemove.get())) return;
                    Integer addDepth = sInRecentTasksAdd.get();
                    if (addDepth != null && addDepth > 0) return;
                    Object task = param.args[0];
                    if (task == null) return;
                    Object atms = readField(param.thisObject, "mService");
                    if (atms == null) atms = sAtms;
                    if (atms == null) return;
                    sAtms = atms;
                    PendingRemoval pending = prepareRemovalForTask(atms, task, null);
                    if (pending != null) {
                        param.setObjectExtra("cm_pending_removal", pending);
                        sHandlingRemove.set(Boolean.TRUE);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object extra = param.getObjectExtra("cm_pending_removal");
                    if (!(extra instanceof PendingRemoval pending)) return;
                    sHandlingRemove.remove();
                    if (!param.hasThrowable()) {
                        dispatchRemoval(pending);
                    }
                }
            });
            hooked++;
        } catch (Throwable t) {
            log("HOOK FAIL RecentTasks#remove (recents swipe up kill): " + t);
        }

        if (hooked > 0) {
            log("HOOK OK system_server RecentsServerKillHooks (hooks=" + hooked + ")");
        }
    }

    private static PendingRemoval prepareRemovalByTaskId(Object atms, int taskId, String reason) {
        if (taskId < 0 || isIgnoredReason(reason)) return null;
        boolean kill = readBool(KEY_RECENTS_SWIPE_UP_KILL_ENABLED, false);
        boolean subsidiary = readBool(KEY_RECENTS_SWIPE_UP_KILL_SUBSIDIARY_ENABLED, false);
        if (!kill && !subsidiary) return null;

        Context ctx = resolveContext(atms);
        if (ctx == null) return null;
        ensureUids(ctx);

        int callingUid = Binder.getCallingUid();
        boolean inWindow = SystemClock.uptimeMillis() <= sCleanWindowUntilMs;
        if (!isCallerAuthorized(callingUid, sLauncherUid, sAthenaUid, inWindow)) return null;

        long ident = Binder.clearCallingIdentity();
        try {
            Object root = readField(atms, "mRootWindowContainer");
            if (root == null) return null;
            Object task = XposedHelpers.callMethod(root, "anyTaskForId", taskId, 1);
            if (task == null) return null;
            return buildPendingRemoval(atms, ctx, task, taskId, kill, subsidiary,
                    inWindow && sCleanWindowClearAll);
        } catch (Throwable t) {
            log("recents server prepareRemovalByTaskId error: " + t);
            return null;
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private static PendingRemoval prepareRemovalForTask(Object atms, Object task, String reason) {
        if (task == null || isIgnoredReason(reason)) return null;
        boolean kill = readBool(KEY_RECENTS_SWIPE_UP_KILL_ENABLED, false);
        boolean subsidiary = readBool(KEY_RECENTS_SWIPE_UP_KILL_SUBSIDIARY_ENABLED, false);
        if (!kill && !subsidiary) return null;

        Context ctx = resolveContext(atms);
        if (ctx == null) return null;
        ensureUids(ctx);

        int callingUid = Binder.getCallingUid();
        boolean inWindow = SystemClock.uptimeMillis() <= sCleanWindowUntilMs;
        if (!isCallerAuthorized(callingUid, sLauncherUid, sAthenaUid, inWindow)) return null;

        long ident = Binder.clearCallingIdentity();
        try {
            int taskId = XposedHelpers.getIntField(task, "mTaskId");
            return buildPendingRemoval(atms, ctx, task, taskId, kill, subsidiary,
                    inWindow && sCleanWindowClearAll);
        } catch (Throwable t) {
            log("recents server prepareRemovalForTask error: " + t);
            return null;
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private static PendingRemoval buildPendingRemoval(
            Object atms,
            Context ctx,
            Object task,
            int taskId,
            boolean kill,
            boolean subsidiary,
            boolean clearAllMode) {
        int userId = XposedHelpers.getIntField(task, "mUserId");
        ComponentName baseComponent = extractTaskComponent(task);
        String pkg = extractTaskPackage(task, baseComponent);
        if (userId < 0 || isProtectedPackage(pkg)) return null;

        List<Integer> otherTaskIds = collectOtherRecentTasks(atms, pkg, userId, taskId);
        Boolean main = (!clearAllMode && subsidiary)
                ? isMainTask(ctx, pkg, userId, baseComponent)
                : null;
        KillAction action = decide(kill, subsidiary, clearAllMode, main, !otherTaskIds.isEmpty());
        if (action == KillAction.NONE) return null;

        Set<Integer> pids = Collections.emptySet();
        if (action == KillAction.KILL_TASK_PROCESS || action == KillAction.DEFERRED_CLEAR_ALL_CHECK) {
            pids = captureTaskPids(task);
        }
        Object ams = resolveAms(atms);
        if (ams == null && action != KillAction.KILL_TASK_PROCESS) return null;
        return new PendingRemoval(atms, ams, ctx, taskId, userId, pkg, action, otherTaskIds, pids);
    }

    private static void dispatchRemoval(final PendingRemoval pending) {
        switch (pending.action) {
            case FORCE_STOP_WITH_SUBSIDIARIES:
                if (!markForceStopScheduled(pending.userId, pending.pkg)) return;
                SystemServerHooks.submitRecentsKillWorker("ColorOSMod-ForceStop", () -> {
                    long ident = Binder.clearCallingIdentity();
                    try {
                        for (Integer extraId : pending.extraTaskIds) {
                            removeTaskDirectly(pending.ams, extraId);
                        }
                    } finally {
                        Binder.restoreCallingIdentity(ident);
                    }
                    if (!sleepQuietly(SINGLE_KILL_DELAY_MS)) return;
                    SystemServerHooks.forceStopAndAwait(pending.ams, pending.pkg, pending.userId);
                });
                break;

            case FORCE_STOP_PACKAGE:
                if (!markForceStopScheduled(pending.userId, pending.pkg)) return;
                SystemServerHooks.submitRecentsKillWorker("ColorOSMod-ForceStop", () -> {
                    if (!sleepQuietly(SINGLE_KILL_DELAY_MS)) return;
                    SystemServerHooks.forceStopAndAwait(pending.ams, pending.pkg, pending.userId);
                });
                break;

            case KILL_TASK_PROCESS:
                if (!markTaskKillScheduled(pending.taskId)) return;
                SystemServerHooks.submitRecentsKillWorker("ColorOSMod-KillTask", () -> {
                    if (!sleepQuietly(SINGLE_KILL_DELAY_MS)) return;
                    long ident = Binder.clearCallingIdentity();
                    try {
                        killPids(pending.capturedPids);
                        if (pending.ams != null) {
                            SystemServerHooks.killTaskProcess(pending.ams, pending.taskId);
                        }
                    } finally {
                        Binder.restoreCallingIdentity(ident);
                    }
                });
                break;

            case DEFERRED_CLEAR_ALL_CHECK:
                SystemServerHooks.submitRecentsKillWorker("ColorOSMod-ClearAllStop", () -> {
                    if (!sleepQuietly(CLEAR_ALL_SETTLE_MS)) return;
                    long ident = Binder.clearCallingIdentity();
                    boolean stillHasCards;
                    try {
                        stillHasCards = !collectOtherRecentTasks(
                                pending.atms, pending.pkg, pending.userId, -1).isEmpty();
                    } finally {
                        Binder.restoreCallingIdentity(ident);
                    }
                    if (!stillHasCards) {
                        if (markForceStopScheduled(pending.userId, pending.pkg)) {
                            SystemServerHooks.forceStopAndAwait(pending.ams, pending.pkg, pending.userId);
                        }
                    } else if (!pending.capturedPids.isEmpty() && markTaskKillScheduled(pending.taskId)) {
                        long killIdent = Binder.clearCallingIdentity();
                        try {
                            killPids(pending.capturedPids);
                        } finally {
                            Binder.restoreCallingIdentity(killIdent);
                        }
                    }
                });
                break;

            default:
                break;
        }
    }

    private static boolean sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void killPids(Set<Integer> pids) {
        if (pids == null || pids.isEmpty()) return;
        int myPid = Process.myPid();
        for (Integer pid : pids) {
            if (pid != null && pid > 0 && pid != myPid) {
                Process.killProcess(pid);
            }
        }
    }

    private static Set<Integer> captureTaskPids(Object task) {
        Set<Integer> pids = new HashSet<>();
        if (task == null) return pids;
        addPid(pids, readField(task, "mRootProcess"));
        try {
            Object top = XposedHelpers.callMethod(task, "getTopNonFinishingActivity");
            if (top != null) {
                addPid(pids, readField(top, "app"));
            }
        } catch (Throwable ignored) {
        }
        return pids;
    }

    private static void addPid(Set<Integer> pids, Object windowProcessController) {
        if (windowProcessController == null) return;
        try {
            Object r = XposedHelpers.callMethod(windowProcessController, "getPid");
            if (r instanceof Integer pid && pid > 0) pids.add(pid);
        } catch (Throwable ignored) {
        }
    }

    private static List<Integer> collectOtherRecentTasks(Object atms, String pkg, int userId, int excludeTaskId) {
        List<Integer> out = new ArrayList<>();
        try {
            Object recentTasks = readField(atms, "mRecentTasks");
            if (recentTasks == null) return out;
            Object raw = XposedHelpers.callMethod(recentTasks, "getRawTasks");
            if (!(raw instanceof Collection<?> tasks)) return out;
            for (Object t : tasks) {
                if (t == null) continue;
                int id = XposedHelpers.getIntField(t, "mTaskId");
                if (id == excludeTaskId) continue;
                if (XposedHelpers.getIntField(t, "mUserId") != userId) continue;
                String tPkg = extractTaskPackage(t, extractTaskComponent(t));
                if (pkg.equals(tPkg)) {
                    out.add(id);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static ComponentName extractTaskComponent(Object task) {
        if (task == null) return null;
        try {
            Object baseIntent = XposedHelpers.callMethod(task, "getBaseIntent");
            if (baseIntent instanceof Intent intent && intent.getComponent() != null) {
                return intent.getComponent();
            }
        } catch (Throwable ignored) {
        }
        Object intentObj = readField(task, "intent");
        if (intentObj instanceof Intent intent && intent.getComponent() != null) {
            return intent.getComponent();
        }
        Object real = readField(task, "realActivity");
        if (real instanceof ComponentName cn) return cn;
        Object orig = readField(task, "origActivity");
        if (orig instanceof ComponentName cn) return cn;
        return null;
    }

    private static String extractTaskPackage(Object task, ComponentName comp) {
        if (comp != null && comp.getPackageName() != null && !comp.getPackageName().isEmpty()) {
            return comp.getPackageName();
        }
        try {
            Object baseIntent = XposedHelpers.callMethod(task, "getBaseIntent");
            if (baseIntent instanceof Intent intent && intent.getPackage() != null
                    && !intent.getPackage().isEmpty()) {
                return intent.getPackage();
            }
        } catch (Throwable ignored) {
        }
        Object intentObj = readField(task, "intent");
        if (intentObj instanceof Intent intent && intent.getPackage() != null
                && !intent.getPackage().isEmpty()) {
            return intent.getPackage();
        }
        return null;
    }

    private static Boolean isMainTask(Context ctx, String pkg, int userId, ComponentName base) {
        if (ctx == null || pkg == null || base == null) return null;
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pm == null) return null;
            Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg);
            List<?> activities = null;
            try {
                activities = (List<?>) XposedHelpers.callMethod(
                        pm, "queryIntentActivitiesAsUser", query,
                        PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS, userId);
            } catch (Throwable ignored) {
            }
            if (activities == null && userId == 0) {
                activities = pm.queryIntentActivities(query, PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS);
            }
            if (activities == null || activities.isEmpty()) return null;
            for (Object obj : activities) {
                if (obj instanceof ResolveInfo ri && ri.activityInfo != null) {
                    ComponentName launcherComp = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
                    if (base.equals(launcherComp)) return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void ensureUids(Context ctx) {
        if (sLauncherUid >= 0 && sAthenaUid >= 0) return;
        PackageManager pm = ctx.getPackageManager();
        if (pm == null) return;
        long ident = Binder.clearCallingIdentity();
        try {
            if (sLauncherUid < 0) {
                try { sLauncherUid = pm.getPackageUid("com.android.launcher", 0); }
                catch (Throwable ignored) { }
            }
            if (sAthenaUid < 0) {
                try { sAthenaUid = pm.getPackageUid("com.oplus.athena", 0); }
                catch (Throwable ignored) { }
            }
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private static Context resolveContext(Object atms) {
        Object ctx = readField(atms, "mContext");
        if (ctx instanceof Context c) return c;
        Object ams = sAms;
        if (ams != null) {
            Object amsCtx = readField(ams, "mContext");
            if (amsCtx instanceof Context c) return c;
        }
        return null;
    }

    private static Object resolveAms(Object atms) {
        Object cached = sAms;
        if (cached != null) return cached;
        Object amInternal = readField(atms, "mAmInternal");
        if (amInternal != null) {
            Object outer = readField(amInternal, "this$0");
            if (outer != null) {
                sAms = outer;
                return outer;
            }
        }
        return null;
    }

    private static Object resolveAtms(Object ams) {
        Object cached = sAtms;
        if (cached != null) return cached;
        if (ams != null) {
            Object atmInternal = readField(ams, "mAtmInternal");
            if (atmInternal != null) {
                Object outer = readField(atmInternal, "this$0");
                if (outer != null) {
                    sAtms = outer;
                    return outer;
                }
            }
        }
        return null;
    }

    private static Object readField(Object target, String name) {
        if (target == null) return null;
        try {
            return XposedHelpers.getObjectField(target, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void cleanup() {
        sAms = null;
        sAtms = null;
        sLauncherUid = -1;
        sAthenaUid = -1;
        sCleanWindowUntilMs = 0L;
        sCleanWindowClearAll = false;
        sRecentForceStops.clear();
        sRecentTaskKills.clear();
    }
}
