package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Set;

/**
 * System-server package visibility filter modeled after Hide My Applist (HMA):
 * hides selected root-environment packages from other non-system applications while
 * allowing system apps and mutual visibility among packages inside the hidden set.
 */
public final class RootEnvironmentHideHooks {
    private RootEnvironmentHideHooks() {}

    public static void hook(ClassLoader loader) {
        try {
            Class<?> appsFilterBase = XposedHelpers.findClass("com.android.server.pm.AppsFilterBase", loader);
            Class<?> packageStateInternal = XposedHelpers.findClass("com.android.server.pm.pkg.PackageStateInternal", loader);
            Class<?> sharedUserApi = XposedHelpers.findClass("com.android.server.pm.pkg.SharedUserApi", loader);
            Class<?> snapshotClass = XposedHelpers.findClass("com.android.server.pm.snapshot.PackageDataSnapshot", loader);

            final Method getPackageName = packageStateInternal.getMethod("getPackageName");
            final Method isSystem = packageStateInternal.getMethod("isSystem");
            final Method getAppId = packageStateInternal.getMethod("getAppId");
            final Method getPackageStates = sharedUserApi.getMethod("getPackageStates");

            Method targetMethod = appsFilterBase.getDeclaredMethod(
                    "shouldFilterApplication",
                    snapshotClass, int.class, Object.class, packageStateInternal, int.class);
            XposedBridge.deoptimize(targetMethod);

            try {
                Class<?> computerEngine = XposedHelpers.findClass("com.android.server.pm.ComputerEngine", loader);
                for (Method m : computerEngine.getDeclaredMethods()) {
                    if ("shouldFilterApplication".equals(m.getName())) {
                        XposedBridge.deoptimize(m);
                    }
                }
            } catch (Throwable ignored) {
            }

            XposedBridge.hookMethod(targetMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Set<String> hidden = getRootEnvHiddenPackages();
                        if (hidden.isEmpty()) return;

                        int callingUid = (Integer) param.args[1];
                        int callingAppId = callingUid % 100000;
                        if (callingAppId < 10000) return;

                        Object targetState = param.args[3];
                        if (targetState == null) return;
                        int targetAppId = (Integer) getAppId.invoke(targetState);
                        if (callingAppId == targetAppId) return;

                        String targetPkg = (String) getPackageName.invoke(targetState);
                        if (targetPkg == null || !hidden.contains(targetPkg)) return;

                        Object callingSetting = param.args[2];
                        if (callingSetting == null) return;
                        if (isCallerExempt(callingSetting, hidden, packageStateInternal, sharedUserApi,
                                getPackageName, isSystem, getPackageStates)) {
                            return;
                        }
                        param.setResult(true);
                    } catch (Throwable ignored) {
                    }
                }
            });
            log("HOOK OK system_server AppsFilterBase#shouldFilterApplication (root env hide)");
        } catch (Throwable t) {
            log("HOOK FAIL system_server root env hide: " + t);
        }
    }

    private static boolean isCallerExempt(Object callingSetting, Set<String> hidden,
                                          Class<?> packageStateInternal, Class<?> sharedUserApi,
                                          Method getPackageName, Method isSystem, Method getPackageStates) {
        try {
            if (packageStateInternal.isInstance(callingSetting)) {
                if (Boolean.TRUE.equals(isSystem.invoke(callingSetting))) return true;
                String callerPkg = (String) getPackageName.invoke(callingSetting);
                return callerPkg != null && hidden.contains(callerPkg);
            }
            if (sharedUserApi.isInstance(callingSetting)) {
                Object statesObj = getPackageStates.invoke(callingSetting);
                if (statesObj instanceof Collection<?> states && !states.isEmpty()) {
                    boolean allSystem = true;
                    for (Object state : states) {
                        if (!packageStateInternal.isInstance(state)) continue;
                        String callerPkg = (String) getPackageName.invoke(state);
                        if (callerPkg != null && hidden.contains(callerPkg)) return true;
                        if (!Boolean.TRUE.equals(isSystem.invoke(state))) allSystem = false;
                    }
                    return allSystem;
                }
            }
        } catch (Throwable ignored) {
            return true;
        }
        return false;
    }
}
