package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.app.TaskInfo;
import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.List;

final class RecentsHideNotRunningHooks {
    static void hook(XC_LoadPackage.LoadPackageParam lp) {
        try {
            RecentsFilterResolver.ResolvedFilter resolved = RecentsFilterResolver.resolve(lp);
            if (resolved == null) {
                log("recents not-running filter: no supported signature");
                return;
            }
            for (Method method : resolved.filterMethods) {
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        if (!readBool(KEY_RECENTS_HIDE_NOT_RUNNING_ENABLED, false) || p.args[2] == null) return;
                        try {
                            List<TaskInfo> tasks = RecentsFilterResolver.extractTasks(p.args[2]);
                            if (tasks.isEmpty()) return;
                            for (TaskInfo task : tasks) {
                                if (XposedHelpers.getBooleanField(task, "isRunning")) return;
                            }
                            p.setResult(true);
                        } catch (Throwable ignored) {
                            // Unknown/mixed task shapes retain the native decision.
                        }
                    }
                });
            }
            log("HOOK OK recents not-running filter: " + resolved.filterClass.getName()
                    + "#" + resolved.filterMethods.get(0).getName());
        } catch (Throwable error) { log("recents not-running filter unavailable: " + error); }
    }

    private RecentsHideNotRunningHooks() {}
}
