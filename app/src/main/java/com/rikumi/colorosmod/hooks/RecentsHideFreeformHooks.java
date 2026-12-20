package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.app.TaskInfo;
import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import java.lang.reflect.Method;
import java.util.List;

final class RecentsHideFreeformHooks {
    static void hook(XC_LoadPackage.LoadPackageParam lp) {
        try {
            RecentsFilterResolver.ResolvedFilter resolved = RecentsFilterResolver.resolve(lp);
            if (resolved == null) {
                log("recents floating task filter: no supported signature");
                return;
            }
            for (Method method : resolved.filterMethods) {
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        if (!readBool(KEY_RECENTS_HIDE_FREEFORM_ENABLED, false) || p.args[2] == null) return;
                        try {
                            List<TaskInfo> tasks = RecentsFilterResolver.extractTasks(p.args[2]);
                            // Preserve native split/mixed cards.
                            if (tasks.size() != 1) return;
                            if (LauncherHooks.isFlexibleFloatingWindow(lp.classLoader, tasks.get(0))) {
                                p.setResult(true);
                            }
                        } catch (Throwable error) { log("recents floating task filter failed: " + error); }
                    }
                });
            }
            log("HOOK OK recents floating task filter: " + resolved.filterClass.getName()
                    + "#" + resolved.filterMethods.get(0).getName());
        } catch (Throwable error) { log("recents floating task filter unavailable: " + error); }
    }

    private RecentsHideFreeformHooks() {}
}
