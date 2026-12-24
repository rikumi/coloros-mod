package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import com.rikumi.colorosmod.SettingsProvider;
import com.rikumi.colorosmod.SystemFontMounts;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Event-driven replacement for the former 2-second backend.sh polling loop:
 * watches process attach and WebView/App Zygote startup inside system_server
 * and triggers SystemFontMounts.scheduleEnsure only when a selected package spawns.
 */
public final class FontMountProcessHooks {
    private static final long DEBOUNCE_MS = 350L;
    private static final Object LOCK = new Object();
    private static ScheduledExecutorService sExecutor;
    private static ScheduledFuture<?> sPendingTask;

    private static volatile Field sProcessNameField;
    private static volatile Field sInfoField;
    private static volatile Class<?> sProcessRecordClass;

    private FontMountProcessHooks() {}

    public static void hook(ClassLoader loader) {
        hookAttachApplication(loader);
        hookZygoteConnect(loader, "android.webkit.WebViewZygote", true);
        hookZygoteConnect(loader, "com.android.server.am.AppZygote", false);
    }

    private static void hookAttachApplication(ClassLoader loader) {
        try {
            Class<?> ams = XposedHelpers.findClass("com.android.server.am.ActivityManagerService", loader);
            int count = 0;
            for (Method m : ams.getDeclaredMethods()) {
                if (!"attachApplicationLocked".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Set<String> targets = getFontMountPackages();
                        if (targets.isEmpty()) return;
                        String matched = matchAttachArgs(param.args, targets);
                        if (matched != null) scheduleEnsure(matched);
                    }
                });
                count++;
            }
            if (count > 0) {
                log("HOOK OK system_server FontMountProcessHooks attachApplicationLocked (" + count + ")");
            }
        } catch (Throwable t) {
            log("HOOK FAIL FontMountProcessHooks attachApplicationLocked: " + t);
        }
    }

    private static void hookZygoteConnect(ClassLoader loader, String className, boolean isWebViewZygote) {
        try {
            Class<?> clazz = XposedHelpers.findClassIfExists(className, loader);
            if (clazz == null) return;
            int count = 0;
            for (Method m : clazz.getDeclaredMethods()) {
                if (!"connectToZygoteIfNeededLocked".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Set<String> targets = getFontMountPackages();
                        if (targets.isEmpty()) return;
                        if (isWebViewZygote) {
                            String pkg = currentWebViewPackage(param.thisObject);
                            if (pkg == null || targets.contains(pkg)) {
                                scheduleEnsure("webview_zygote");
                            }
                            return;
                        }
                        String appPkg = readAppZygotePackage(param.thisObject);
                        if (appPkg != null && targets.contains(appPkg)) {
                            scheduleEnsure(appPkg + "_zygote");
                        }
                    }
                });
                count++;
            }
            if (count > 0) {
                log("HOOK OK system_server FontMountProcessHooks " + className + " (" + count + ")");
            }
        } catch (Throwable t) {
            log("HOOK FAIL FontMountProcessHooks " + className + ": " + t);
        }
    }

    private static String matchAttachArgs(Object[] args, Set<String> targets) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg == null) continue;
            if ("com.android.server.am.ProcessRecord".equals(arg.getClass().getName())) {
                return matchProcessRecord(arg, targets);
            }
        }
        return null;
    }

    private static String matchProcessRecord(Object record, Set<String> targets) {
        try {
            Class<?> cls = record.getClass();
            if (sProcessRecordClass != cls) {
                Field procName = null;
                Field info = null;
                for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                    if (procName == null) {
                        try {
                            procName = c.getDeclaredField("processName");
                            procName.setAccessible(true);
                        } catch (NoSuchFieldException ignored) {}
                    }
                    if (info == null) {
                        try {
                            info = c.getDeclaredField("info");
                            info.setAccessible(true);
                        } catch (NoSuchFieldException ignored) {}
                    }
                }
                sProcessNameField = procName;
                sInfoField = info;
                sProcessRecordClass = cls;
            }
            Field infoField = sInfoField;
            if (infoField != null) {
                Object aiObj = infoField.get(record);
                if (aiObj instanceof ApplicationInfo) {
                    String pkg = ((ApplicationInfo) aiObj).packageName;
                    if (pkg != null && targets.contains(pkg)) return pkg;
                }
            }
            Field procField = sProcessNameField;
            if (procField != null) {
                Object pnObj = procField.get(record);
                if (pnObj instanceof String) {
                    String pn = (String) pnObj;
                    if (matchesSelectedProcess(pn, targets)) return pn;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean matchesSelectedProcess(String processName, Set<String> targets) {
        if (processName == null || processName.isEmpty()) return false;
        int colon = processName.indexOf(':');
        String base = colon >= 0 ? processName.substring(0, colon) : processName;
        if (targets.contains(base)) return true;
        if (base.endsWith("_zygote")) {
            String host = base.substring(0, base.length() - "_zygote".length());
            if (targets.contains(host)) return true;
        }
        return false;
    }

    private static String currentWebViewPackage(Object webViewZygote) {
        try {
            Class<?> clazz = webViewZygote != null
                    ? webViewZygote.getClass()
                    : Class.forName("android.webkit.WebViewZygote");
            Object pkgInfo = XposedHelpers.getStaticObjectField(clazz, "sPackage");
            if (pkgInfo != null) {
                Object name = XposedHelpers.getObjectField(pkgInfo, "packageName");
                if (name instanceof String) return (String) name;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String readAppZygotePackage(Object appZygote) {
        if (appZygote == null) return null;
        try {
            Object ai = XposedHelpers.getObjectField(appZygote, "mAppInfo");
            if (ai instanceof ApplicationInfo) {
                return ((ApplicationInfo) ai).packageName;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void scheduleEnsure(String reason) {
        synchronized (LOCK) {
            if (sExecutor == null) {
                sExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "colorosmod-font-mount-trigger");
                    t.setDaemon(true);
                    return t;
                });
            }
            if (sPendingTask != null) {
                sPendingTask.cancel(false);
            }
            sPendingTask = sExecutor.schedule(() -> triggerEnsure(reason), DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        }
    }

    private static void triggerEnsure(String reason) {
        try {
            if (getFontMountPackages().isEmpty()) return;
            Context ctx = getSystemContext();
            if (ctx == null) return;
            ctx.getContentResolver().call(SettingsProvider.NOTIFY_URI, SystemFontMounts.METHOD_ENSURE, reason, null);
        } catch (Throwable t) {
            log("FontMountProcessHooks ensure call failed (" + reason + "): " + t);
        }
    }

    private static Context getSystemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = XposedHelpers.callStaticMethod(at, "currentApplication");
            if (app instanceof Context) return (Context) app;
            Object thread = XposedHelpers.callStaticMethod(at, "currentActivityThread");
            if (thread != null) {
                Object sysCtx = XposedHelpers.callMethod(thread, "getSystemContext");
                if (sysCtx instanceof Context) return (Context) sysCtx;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
