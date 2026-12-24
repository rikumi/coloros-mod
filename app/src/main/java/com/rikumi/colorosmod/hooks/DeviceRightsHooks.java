package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBool;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.Process;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceControl;
import com.rikumi.colorosmod.XposedInit;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import io.github.libxposed.api.XposedInterface;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

/**
 * Device rights hooks:
 * 1. Disable FLAG_SECURE (screenshots & screen recording), modeled after DisableFlagSecure.
 * 2. Block screenshot & screen recording detection callbacks from apps.
 * 3. Hide developer options & wired/wireless USB debugging state, modeled after USBHide.
 */
@SuppressLint({"PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi"})
public final class DeviceRightsHooks {
    public static final String KEY_DISABLE_FLAG_SECURE = "disable_flag_secure_enabled";
    public static final String KEY_BLOCK_SCREENSHOT_EVENTS = "block_screenshot_events_enabled";
    public static final String KEY_HIDE_DEV_USB_DEBUG = "hide_dev_usb_debug_enabled";

    private static final int FLAG_SECURE = 0x2000;
    private static final int VIRTUAL_DISPLAY_FLAG_SECURE = 0x4;

    private static final Set<String> NON_SECURE_VIRTUAL_DISPLAY_PKGS = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "com.oplus.cast",
                    "com.oplus.linker",
                    "com.oplus.ocar",
                    "com.heytap.opluscarlink")));
    private static final String[] NON_SECURE_VIRTUAL_DISPLAY_PREFIXES = {
            "com.hpplay", "com.coloros.synergy", "com.oplus.synergy", "com.heytap.synergy"
    };
    private static final String[] NON_SECURE_VIRTUAL_DISPLAY_KEYWORDS = {
            "cast", "synergy", "hpplay", "wifi-display", "wireless_display", "screenshare"
    };

    private static final ThreadLocal<Boolean> sSkipSecureDisplay = new ThreadLocal<>();

    private DeviceRightsHooks() {}

    private static Class<?> findClassIfExists(ClassLoader loader, String name) {
        if (loader == null) return null;
        try {
            return loader.loadClass(name);
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }

    private static void deoptimizeMethods(Class<?> clazz, String... names) {
        if (clazz == null) return;
        List<String> list = Arrays.asList(names);
        for (Method m : clazz.getDeclaredMethods()) {
            if (list.contains(m.getName())) {
                XposedBridge.deoptimize(m);
            }
        }
    }

    private static int hookAllByName(Class<?> clazz, String name, XposedInterface.Hooker hooker) {
        if (clazz == null) return 0;
        int count = 0;
        for (Method m : clazz.getDeclaredMethods()) {
            if (name.equals(m.getName())) {
                try {
                    XposedBridge.hookChain(m, hooker);
                    count++;
                } catch (Throwable ignored) {
                }
            }
        }
        return count;
    }

    // =========================================================================
    // System Server Entry
    // =========================================================================

    public static void hookSystemServer(ClassLoader loader) {
        installDisableFlagSecureSystemServer(loader);
        installBlockScreenshotEvents(loader);
        UsbHidePlane.install(loader);
        log("HOOK OK system_server DeviceRightsHooks");
    }

    public static void hookAppProcess(ClassLoader loader, String packageName) {
        if ("com.oplus.screenshot".equals(packageName)) {
            if (Build.VERSION.SDK_INT >= 35) {
                Class<?> builder = findClassIfExists(loader, "com.oplus.screenshot.OplusScreenCapture$CaptureArgs$Builder");
                if (builder != null) {
                    try {
                        Method setUid = builder.getDeclaredMethod("setUid", long.class);
                        XposedBridge.hookChain(setUid, chain -> {
                            if (readBool(KEY_DISABLE_FLAG_SECURE, false)) {
                                Object[] args = chain.getArgs().toArray(new Object[0]);
                                args[0] = -1L;
                                return chain.proceed(args);
                            }
                            return chain.proceed();
                        });
                    } catch (Throwable t) {
                        log("HOOK FAIL DeviceRights OplusScreenCapture.setUid: " + t);
                    }
                }
            }
            hookOplusScreenshotBuffer(loader);
            hookScreenshotHardwareBuffer(loader);
            hookScreenCapture(loader);
        } else if ("com.oplus.screenrecorder".equals(packageName)) {
            hookOplusScreenshotBuffer(loader);
            Class<?> infoMonitor = findClassIfExists(loader, "com.oplus.display.OplusInfoMonitor");
            if (infoMonitor != null) {
                hookAllByName(infoMonitor, "registerSfEvent", chain -> {
                    if (readBool(KEY_DISABLE_FLAG_SECURE, false)) {
                        Object arg0 = chain.getArg(0);
                        Object arg2 = chain.getArg(2);
                        String clsName = arg0 != null ? arg0.getClass().getName() : "";
                        if ("com.oplus.screenrecordersecure".equals(arg2)
                                && clsName.startsWith("com.oplus.screenrecorder.")) {
                            return null;
                        }
                    }
                    return chain.proceed();
                });
            }
        } else if ("com.oplus.appplatform".equals(packageName)) {
            hookOplusScreenshotBuffer(loader);
            hookScreenshotHardwareBuffer(loader);
            hookScreenCapture(loader);
        } else if ("com.android.systemui".equals(packageName)) {
            if (Build.VERSION.SDK_INT < 34) {
                hookScreenCapture(loader);
            }
            hookScreenshotHardwareBuffer(loader);
        }
        hookAppSecureSurface(loader);
        hookSkipScreenshot(loader);
        hookRecentsScreenshot(loader);
    }

    // =========================================================================
    // 1. Disable FLAG_SECURE
    // =========================================================================

    private static void installDisableFlagSecureSystemServer(ClassLoader loader) {
        try {
            deoptimizeMethods(findClassIfExists(loader, "com.android.server.wm.WindowStateAnimator"), "createSurfaceLocked");
            deoptimizeMethods(findClassIfExists(loader, "com.android.server.wm.WindowManagerService"), "relayoutWindow");
            for (int i = 0; i < 20; i++) {
                Class<?> lambda = findClassIfExists(loader, "com.android.server.wm.RootWindowContainer$$ExternalSyntheticLambda" + i);
                if (lambda != null && BiConsumer.class.isAssignableFrom(lambda)) {
                    deoptimizeMethods(lambda, "accept");
                }
                Class<?> pred = findClassIfExists(loader, "com.android.server.wm.DisplayContent$" + i);
                if (pred != null && BiPredicate.class.isAssignableFrom(pred)) {
                    deoptimizeMethods(pred, "test");
                }
            }
        } catch (Throwable t) {
            log("HOOK FAIL DisableFlagSecure deoptimize: " + t);
        }

        try {
            Class<?> windowState = loader.loadClass("com.android.server.wm.WindowState");
            Method isSecureLocked = windowState.getDeclaredMethod("isSecureLocked");
            XposedBridge.hookChain(isSecureLocked, chain -> {
                if (readBool(KEY_DISABLE_FLAG_SECURE, false)) return Boolean.FALSE;
                return chain.proceed();
            });
        } catch (Throwable t) {
            log("HOOK FAIL DisableFlagSecure WindowState: " + t);
        }

        hookScreenCapture(loader);
        hookSecureContentPolicyBuilders(loader);
        hookScreenshotHardwareBuffer(loader);
        hookSkipScreenshot(loader);
        hookDisplayControl(loader);
        hookVirtualDisplayLocked(loader);

        if (Build.VERSION.SDK_INT < 34) {
            try {
                Class<?> ams = loader.loadClass("com.android.server.am.ActivityManagerService");
                Method checkPerm = ams.getDeclaredMethod("checkPermission", String.class, int.class, int.class);
                XposedBridge.hookChain(checkPerm, chain -> {
                    if (readBool(KEY_DISABLE_FLAG_SECURE, false)
                            && "android.permission.CAPTURE_BLACKOUT_CONTENT".equals(chain.getArg(0))) {
                        Object[] args = chain.getArgs().toArray(new Object[0]);
                        args[0] = "android.permission.READ_FRAME_BUFFER";
                        return chain.proceed(args);
                    }
                    return chain.proceed();
                });
            } catch (Throwable t) {
                log("HOOK FAIL DisableFlagSecure AMS checkPermission: " + t);
            }
        }

        Class<?> wmImpl = findClassIfExists(loader, "com.android.server.wm.WindowManagerServiceImpl");
        if (wmImpl != null) {
            hookAllByName(wmImpl, "notAllowCaptureDisplay", chain -> {
                if (readBool(KEY_DISABLE_FLAG_SECURE, false)) return Boolean.FALSE;
                return chain.proceed();
            });
        }
        Class<?> wmScreenshot = findClassIfExists(loader, "com.android.server.wm.WmScreenshotController");
        if (wmScreenshot != null) {
            hookAllByName(wmScreenshot, "canBeScreenshotTarget", chain -> {
                if (readBool(KEY_DISABLE_FLAG_SECURE, false)) return Boolean.TRUE;
                return chain.proceed();
            });
        }
        Class<?> oplusLongshot = findClassIfExists(loader, "com.android.server.wm.OplusLongshotMainWindow");
        if (oplusLongshot != null) {
            hookAllByName(oplusLongshot, "hasSecure", chain -> {
                if (readBool(KEY_DISABLE_FLAG_SECURE, false)) return Boolean.FALSE;
                return chain.proceed();
            });
        }
    }

    private static void hookScreenCapture(ClassLoader loader) {
        try {
            Class<?> captureClass = findClassIfExists(loader, "android.window.ScreenCaptureInternal");
            Class<?> argsClass = captureClass != null
                    ? findClassIfExists(loader, "android.window.ScreenCaptureInternal$CaptureArgs")
                    : null;
            if (captureClass == null || argsClass == null) {
                if (Build.VERSION.SDK_INT >= 34) {
                    captureClass = loader.loadClass("android.window.ScreenCapture");
                    argsClass = loader.loadClass("android.window.ScreenCapture$CaptureArgs");
                } else {
                    captureClass = SurfaceControl.class;
                    argsClass = loader.loadClass("android.view.SurfaceControl$CaptureArgs");
                }
            }
            Field targetField;
            boolean isIntPolicy = false;
            try {
                targetField = argsClass.getDeclaredField("mSecureContentPolicy");
                isIntPolicy = targetField.getType() == int.class;
            } catch (NoSuchFieldException ignored) {
                targetField = argsClass.getDeclaredField("mCaptureSecureLayers");
            }
            targetField.setAccessible(true);
            final Field finalField = targetField;
            final boolean finalIsIntPolicy = isIntPolicy;
            XposedInterface.Hooker hooker = chain -> {
                if (readBool(KEY_DISABLE_FLAG_SECURE, false)) {
                    Object arg = chain.getArg(0);
                    if (arg != null) {
                        try {
                            if (finalIsIntPolicy) {
                                finalField.setInt(arg, 1);
                            } else {
                                finalField.setBoolean(arg, true);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                return chain.proceed();
            };
            hookAllByName(captureClass, "nativeCaptureDisplay", hooker);
            hookAllByName(captureClass, "nativeCaptureLayers", hooker);
        } catch (Throwable t) {
            log("HOOK FAIL DisableFlagSecure ScreenCapture: " + t);
        }
    }

    private static void hookSecureContentPolicyBuilders(ClassLoader loader) {
        String[] builders = {
                "android.window.ScreenCaptureInternal$DisplayCaptureArgs$Builder",
                "android.window.ScreenCaptureInternal$CaptureArgs$Builder",
                "android.window.ScreenCapture$ScreenCaptureParams$Builder",
                "android.view.SurfaceControl$CaptureArgs$Builder"
        };
        for (String name : builders) {
            Class<?> clazz = findClassIfExists(loader, name);
            if (clazz == null) continue;
            try {
                Method m = clazz.getDeclaredMethod("setSecureContentPolicy", int.class);
                XposedBridge.hookChain(m, chain -> {
                    if (readBool(KEY_DISABLE_FLAG_SECURE, false)) {
                        Object[] args = chain.getArgs().toArray(new Object[0]);
                        args[0] = 1;
                        return chain.proceed(args);
                    }
                    return chain.proceed();
                });
            } catch (Throwable ignored) {
            }
        }
    }

    private static void hookScreenshotHardwareBuffer(ClassLoader loader) {
        String[] classes = Build.VERSION.SDK_INT >= 34
                ? new String[]{"android.window.ScreenCapture$ScreenshotHardwareBuffer", "android.window.ScreenCaptureInternal$ScreenshotHardwareBuffer"}
                : new String[]{"android.view.SurfaceControl$ScreenshotHardwareBuffer"};
        for (String name : classes) {
            Class<?> clazz = findClassIfExists(loader, name);
            if (clazz == null) continue;
            try {
                Method m = clazz.getDeclaredMethod("containsSecureLayers");
                XposedBridge.hookChain(m, chain -> {
                    if (readBool(KEY_DISABLE_FLAG_SECURE, false)) return Boolean.FALSE;
                    return chain.proceed();
                });
            } catch (Throwable ignored) {
            }
        }
    }

    private static void hookOplusScreenshotBuffer(ClassLoader loader) {
        Class<?> clazz = findClassIfExists(loader, "com.oplus.screenshot.OplusScreenCapture$ScreenshotHardwareBuffer");
        if (clazz == null) return;
        try {
            Method m = clazz.getDeclaredMethod("containsSecureLayers");
            XposedBridge.hookChain(m, chain -> {
                if (readBool(KEY_DISABLE_FLAG_SECURE, false)) return Boolean.FALSE;
                return chain.proceed();
            });
        } catch (Throwable ignored) {
        }
    }

    private static void hookSkipScreenshot(ClassLoader loader) {
        Class<?> tx = findClassIfExists(loader, "android.view.SurfaceControl$Transaction");
        if (tx == null) return;
        for (Method m : tx.getDeclaredMethods()) {
            if ("setSkipScreenshot".equals(m.getName()) && m.getParameterCount() == 2) {
                try {
                    XposedBridge.hookChain(m, chain -> {
                        if (readBool(KEY_DISABLE_FLAG_SECURE, false) && Boolean.TRUE.equals(chain.getArg(1))) {
                            Object[] args = chain.getArgs().toArray(new Object[0]);
                            args[1] = Boolean.FALSE;
                            return chain.proceed(args);
                        }
                        return chain.proceed();
                    });
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void hookAppSecureSurface(ClassLoader loader) {
        Class<?> windowClazz = findClassIfExists(loader, "android.view.Window");
        if (windowClazz != null) {
            for (Method m : windowClazz.getDeclaredMethods()) {
                if ("addFlags".equals(m.getName())) {
                    try {
                        XposedBridge.hookChain(m, chain -> {
                            if (readBool(KEY_DISABLE_FLAG_SECURE, false)) {
                                Object[] args = chain.getArgs().toArray(new Object[0]);
                                if (args.length > 0 && args[0] instanceof Integer) {
                                    args[0] = ((Integer) args[0]) & ~FLAG_SECURE;
                                    return chain.proceed(args);
                                }
                            }
                            return chain.proceed();
                        });
                    } catch (Throwable ignored) {
                    }
                } else if ("setFlags".equals(m.getName()) && m.getParameterCount() == 2) {
                    try {
                        XposedBridge.hookChain(m, chain -> {
                            if (readBool(KEY_DISABLE_FLAG_SECURE, false)) {
                                Object[] args = chain.getArgs().toArray(new Object[0]);
                                if (args[0] instanceof Integer && args[1] instanceof Integer) {
                                    int flags = (Integer) args[0];
                                    int mask = (Integer) args[1];
                                    if ((mask & FLAG_SECURE) != 0) {
                                        args[0] = flags & ~FLAG_SECURE;
                                        args[1] = mask | FLAG_SECURE;
                                        return chain.proceed(args);
                                    }
                                }
                            }
                            return chain.proceed();
                        });
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        Class<?> scBuilder = findClassIfExists(loader, "android.view.SurfaceControl$Builder");
        if (scBuilder != null) {
            try {
                Method m = scBuilder.getDeclaredMethod("setSecure", boolean.class);
                XposedBridge.hookChain(m, chain -> {
                    if (readBool(KEY_DISABLE_FLAG_SECURE, false)) {
                        return chain.proceed(new Object[]{Boolean.FALSE});
                    }
                    return chain.proceed();
                });
            } catch (Throwable ignored) {
            }
        }
        Class<?> scTx = findClassIfExists(loader, "android.view.SurfaceControl$Transaction");
        if (scTx != null) {
            for (Method m : scTx.getDeclaredMethods()) {
                if ("setSecure".equals(m.getName()) && m.getParameterCount() == 2) {
                    try {
                        XposedBridge.hookChain(m, chain -> {
                            if (readBool(KEY_DISABLE_FLAG_SECURE, false)) {
                                Object[] args = chain.getArgs().toArray(new Object[0]);
                                args[1] = Boolean.FALSE;
                                return chain.proceed(args);
                            }
                            return chain.proceed();
                        });
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        Class<?> surfaceView = findClassIfExists(loader, "android.view.SurfaceView");
        if (surfaceView != null) {
            try {
                Method m = surfaceView.getDeclaredMethod("setSecure", boolean.class);
                XposedBridge.hookChain(m, chain -> {
                    if (readBool(KEY_DISABLE_FLAG_SECURE, false)) {
                        return chain.proceed(new Object[]{Boolean.FALSE});
                    }
                    return chain.proceed();
                });
            } catch (Throwable ignored) {
            }
        }
    }

    private static void hookRecentsScreenshot(ClassLoader loader) {
        Class<?> activityClazz = findClassIfExists(loader, "android.app.Activity");
        if (activityClazz == null) return;
        try {
            Method m = activityClazz.getDeclaredMethod("setRecentsScreenshotEnabled", boolean.class);
            XposedBridge.hookChain(m, chain -> {
                if (readBool(KEY_DISABLE_FLAG_SECURE, false)) {
                    return chain.proceed(new Object[]{Boolean.TRUE});
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {
        }
    }

    private static boolean isSecureDisplayDisabledByProp() {
        try {
            Object val = Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class, String.class)
                    .invoke(null, "persist.sys.screenshot.disable_secure_display", "");
            return "1".equals(val);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isExcludedDisplayName(String name) {
        if (name == null || name.isEmpty()) return false;
        for (String pkg : NON_SECURE_VIRTUAL_DISPLAY_PKGS) {
            if (name.contains(pkg)) return true;
        }
        for (String prefix : NON_SECURE_VIRTUAL_DISPLAY_PREFIXES) {
            if (name.contains(prefix)) return true;
        }
        return false;
    }

    private static boolean shouldForceSecureVirtualDisplay(String pkg, String name) {
        if (isSecureDisplayDisabledByProp()) return false;
        if (pkg != null && !pkg.isEmpty()) {
            if (NON_SECURE_VIRTUAL_DISPLAY_PKGS.contains(pkg)) return false;
            for (String prefix : NON_SECURE_VIRTUAL_DISPLAY_PREFIXES) {
                if (pkg.startsWith(prefix)) return false;
            }
        }
        if (name != null && !name.isEmpty()) {
            String lower = name.toLowerCase(Locale.ROOT);
            for (String kw : NON_SECURE_VIRTUAL_DISPLAY_KEYWORDS) {
                if (lower.contains(kw)) return false;
            }
        }
        return true;
    }

    private static void hookDisplayControl(ClassLoader loader) {
        try {
            Class<?> target = Build.VERSION.SDK_INT >= 34
                    ? loader.loadClass("com.android.server.display.DisplayControl")
                    : SurfaceControl.class;
            final ClassLoader targetLoader = target.getClassLoader();
            String methodName = Build.VERSION.SDK_INT >= 35 ? "createVirtualDisplay" : "createDisplay";
            for (Method m : target.getDeclaredMethods()) {
                if (!methodName.equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 2 || pt[0] != String.class || pt[1] != boolean.class) continue;
                if (pt.length != 2 && Build.VERSION.SDK_INT < 37) continue;
                XposedBridge.hookChain(m, chain -> {
                    if (!readBool(KEY_DISABLE_FLAG_SECURE, false)) return chain.proceed();
                    if (Build.VERSION.SDK_INT < 34) {
                        for (StackTraceElement el : new Throwable().getStackTrace()) {
                            if ("createVirtualDisplayLocked".equals(el.getMethodName())) {
                                Class<?> caller = findClassIfExists(loader, el.getClassName());
                                if (caller != null && caller.getClassLoader() == targetLoader) {
                                    return chain.proceed();
                                }
                            }
                        }
                    }
                    if (!Boolean.TRUE.equals(sSkipSecureDisplay.get())) {
                        String name = chain.getArg(0) instanceof String ? (String) chain.getArg(0) : "";
                        if (!isExcludedDisplayName(name) && !isSecureDisplayDisabledByProp()) {
                            Object[] args = chain.getArgs().toArray(new Object[0]);
                            args[1] = Boolean.TRUE;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) {
            log("HOOK FAIL DisableFlagSecure DisplayControl: " + t);
        }
    }

    private static void hookVirtualDisplayLocked(ClassLoader loader) {
        List<String> classes = Build.VERSION.SDK_INT >= 37
                ? Arrays.asList("com.android.server.display.VirtualDisplayAdapter", "com.android.server.display.DisplayManagerService")
                : Collections.singletonList("com.android.server.display.VirtualDisplayAdapter");
        for (String clsName : classes) {
            Class<?> clazz = findClassIfExists(loader, clsName);
            if (clazz == null) continue;
            for (Method method : clazz.getDeclaredMethods()) {
                if (!"createVirtualDisplayLocked".equals(method.getName())) continue;
                Class<?>[] pt = method.getParameterTypes();
                int surfaceIdx = -1;
                for (int i = 0; i < pt.length; i++) {
                    if (pt[i] == Surface.class) {
                        surfaceIdx = i;
                        break;
                    }
                }
                if (surfaceIdx < 0 || surfaceIdx + 1 >= pt.length || pt[surfaceIdx + 1] != int.class) continue;
                final int flagsIdx = surfaceIdx + 1;
                int projIdx = -1;
                for (int i = 0; i < pt.length; i++) {
                    if ("android.media.projection.IMediaProjection".equals(pt[i].getName())) {
                        projIdx = i;
                        break;
                    }
                }
                if (projIdx < 0) projIdx = 1;
                if (projIdx + 3 >= pt.length || pt[projIdx + 1] != int.class) continue;
                final int finalProjIdx = projIdx;
                final int uidIdx = projIdx + 1;
                final int pkgIdx = projIdx + 2;
                final int nameIdx = projIdx + 3;
                try {
                    XposedBridge.hookChain(method, chain -> {
                        if (!readBool(KEY_DISABLE_FLAG_SECURE, false)) return chain.proceed();
                        int uid = chain.getArg(uidIdx) instanceof Integer ? (Integer) chain.getArg(uidIdx) : 1000;
                        Object projection = chain.getArg(finalProjIdx);
                        if (uid >= 10000 && projection == null) return chain.proceed();
                        String pkg = chain.getArg(pkgIdx) instanceof String ? (String) chain.getArg(pkgIdx) : null;
                        String name = chain.getArg(nameIdx) instanceof String ? (String) chain.getArg(nameIdx) : null;
                        boolean forceSecure = shouldForceSecureVirtualDisplay(pkg, name);
                        Boolean prev = sSkipSecureDisplay.get();
                        sSkipSecureDisplay.set(!forceSecure);
                        try {
                            if (forceSecure && chain.getArg(flagsIdx) instanceof Integer) {
                                int flags = (Integer) chain.getArg(flagsIdx);
                                if ((flags & VIRTUAL_DISPLAY_FLAG_SECURE) == 0) {
                                    Object[] args = chain.getArgs().toArray(new Object[0]);
                                    args[flagsIdx] = flags | VIRTUAL_DISPLAY_FLAG_SECURE;
                                    return chain.proceed(args);
                                }
                            }
                            return chain.proceed();
                        } finally {
                            sSkipSecureDisplay.set(prev);
                        }
                    });
                } catch (Throwable t) {
                    log("HOOK FAIL DisableFlagSecure createVirtualDisplayLocked: " + t);
                }
            }
        }
    }

    // =========================================================================
    // 2. Block Screenshot & Screen Recording Detection Events
    // =========================================================================

    private static void installBlockScreenshotEvents(ClassLoader loader) {
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                Class<?> atms = loader.loadClass("com.android.server.wm.ActivityTaskManagerService");
                Class<?> ibinder = loader.loadClass("android.os.IBinder");
                Class<?> observer = loader.loadClass("android.app.IScreenCaptureObserver");
                Method register = atms.getDeclaredMethod("registerScreenCaptureObserver", ibinder, observer);
                XposedBridge.hookChain(register, chain -> {
                    if (readBool(KEY_BLOCK_SCREENSHOT_EVENTS, false)) return null;
                    return chain.proceed();
                });
            } catch (Throwable t) {
                log("HOOK FAIL BlockScreenshotEvents ATMS: " + t);
            }

            try {
                Class<?> wms = loader.loadClass("com.android.server.wm.WindowManagerService");
                Method notify = wms.getDeclaredMethod("notifyScreenshotListeners", int.class);
                XposedBridge.hookChain(notify, chain -> {
                    if (readBool(KEY_BLOCK_SCREENSHOT_EVENTS, false)) {
                        return Collections.emptyList();
                    }
                    return chain.proceed();
                });
            } catch (Throwable t) {
                log("HOOK FAIL BlockScreenshotEvents notifyScreenshotListeners: " + t);
            }
        }

        if (Build.VERSION.SDK_INT >= 35) {
            try {
                Class<?> wms = loader.loadClass("com.android.server.wm.WindowManagerService");
                Class<?> callback = loader.loadClass("android.window.IScreenRecordingCallback");
                Method register = wms.getDeclaredMethod("registerScreenRecordingCallback", callback);
                XposedBridge.hookChain(register, chain -> {
                    if (readBool(KEY_BLOCK_SCREENSHOT_EVENTS, false)) return Boolean.FALSE;
                    return chain.proceed();
                });
            } catch (Throwable t) {
                log("HOOK FAIL BlockScreenshotEvents registerScreenRecordingCallback: " + t);
            }

            Class<?> srController = findClassIfExists(loader, "com.android.server.wm.ScreenRecordingCallbackController");
            if (srController != null) {
                hookAllByName(srController, "dispatchCallbacks", chain -> {
                    if (readBool(KEY_BLOCK_SCREENSHOT_EVENTS, false)) return null;
                    return chain.proceed();
                });
            }
        }
    }

    // =========================================================================
    // 3. Hide Developer Options & Wired / Wireless USB Debugging (USBHide)
    // =========================================================================

    private static final class UsbHidePlane {
        private static final int FIRST_APPLICATION_UID = 10000;
        private static final int PER_USER_RANGE = 100000;
        private static final long PAIRING_WINDOW_MS = 5L;
        private static final String ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE";
        private static final String EXTRA_ADB = "adb";
        private static final String SETTINGS_PROVIDER = "com.android.providers.settings.SettingsProvider";
        private static final String ADBD_SOCKET_NAME = "adbd";
        private static final String ADBD_SOCKET_PATH = "/dev/socket/adbd";
        private static final String ADBD_PRIV_SOCKET_NAME = ".adbd_priv/adbd";
        private static final String ADBD_PRIV_SOCKET_PATH = "/dev/socket/.adbd_priv/adbd";
        private static final ConcurrentHashMap<Integer, Boolean> sThirdPartyAppIdCache = new ConcurrentHashMap<>();

        private static final ThreadLocal<int[]> sMaskDepth = ThreadLocal.withInitial(() -> new int[1]);
        private static final ThreadLocal<Boolean> sNotifyFromThirdParty = new ThreadLocal<>();
        private static final ThreadLocal<PendingNotify> sPendingNotify = ThreadLocal.withInitial(PendingNotify::new);

        private static volatile Method sSettingNameMethod;
        private static volatile Class<?> sSettingNameOwner;
        private static volatile Method sRowId;
        private static volatile Method sRowIsNull;
        private static volatile Method sRowPreserved;
        private static volatile Class<?> sRowOwner;

        private static final class PendingNotify {
            long at;
            String table;
        }

        static void install(ClassLoader loader) {
            installAdbSocketRedirect();
            installUsbBroadcastPlane(loader);

            final AtomicBoolean providerInstalled = new AtomicBoolean(false);
            Class<?> existingProvider = findClassIfExists(loader, SETTINGS_PROVIDER);
            if (existingProvider != null && providerInstalled.compareAndSet(false, true)) {
                installProviderHooks(existingProvider);
                installContentEventPlane(loader);
            } else {
                Class<?> cpClazz = findClassIfExists(loader, "android.content.ContentProvider");
                if (cpClazz != null) {
                    hookAllByName(cpClazz, "attachInfo", chain -> {
                        Object self = chain.getThisObject();
                        if (!providerInstalled.get() && self != null && isSettingsProvider(self, chain.getArg(1))) {
                            if (providerInstalled.compareAndSet(false, true)) {
                                try {
                                    installProviderHooks(self.getClass());
                                    installContentEventPlane(loader);
                                } catch (Throwable t) {
                                    log("HOOK FAIL UsbHide SettingsProvider attach: " + t);
                                }
                            }
                        }
                        return chain.proceed();
                    });
                }
            }
        }

        private static void installAdbSocketRedirect() {
            try {
                XposedInterface.Hooker redirectHook = chain -> {
                    Object arg0 = chain.getArg(0);
                    if (arg0 instanceof LocalSocketAddress) {
                        LocalSocketAddress addr = (LocalSocketAddress) arg0;
                        if (addr.getNamespace() == LocalSocketAddress.Namespace.RESERVED
                                && ADBD_SOCKET_NAME.equals(addr.getName())
                                && !new File(ADBD_SOCKET_PATH).exists()
                                && new File(ADBD_PRIV_SOCKET_PATH).exists()) {
                            Object[] args = chain.getArgs().toArray(new Object[0]);
                            args[0] = new LocalSocketAddress(
                                    ADBD_PRIV_SOCKET_NAME, LocalSocketAddress.Namespace.RESERVED);
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                };
                int hooked = hookAllByName(LocalSocket.class, "connect", redirectHook);
                if (hooked > 0) {
                    log("HOOK OK UsbHide LocalSocket.connect adbd redirect (" + hooked + ")");
                }
            } catch (Throwable t) {
                log("HOOK FAIL UsbHide LocalSocket.connect redirect: " + t);
            }
        }

        private static boolean isThirdParty(int uid) {
            int appId = uid % PER_USER_RANGE;
            if (appId < FIRST_APPLICATION_UID) return false;
            Boolean cached = sThirdPartyAppIdCache.get(appId);
            if (cached != null) return cached;
            Boolean resolved = resolveThirdPartyUid(uid);
            if (resolved != null) {
                if (sThirdPartyAppIdCache.size() > 512) sThirdPartyAppIdCache.clear();
                sThirdPartyAppIdCache.put(appId, resolved);
                return resolved;
            }
            return true;
        }

        private static Boolean resolveThirdPartyUid(int uid) {
            long identity = Binder.clearCallingIdentity();
            try {
                Context ctx = getSystemContext();
                if (ctx == null) return null;
                PackageManager pm = ctx.getPackageManager();
                if (pm == null) return null;
                String[] pkgs = pm.getPackagesForUid(uid);
                if (pkgs == null || pkgs.length == 0) return null;
                for (String pkg : pkgs) {
                    if (XposedInit.MODULE_PACKAGE.equals(pkg)) return false;
                    try {
                        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        if ((ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) {
                            return false;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return true;
            } catch (Throwable ignored) {
                return null;
            } finally {
                Binder.restoreCallingIdentity(identity);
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

        private static boolean shouldMaskCaller() {
            int callingUid = Binder.getCallingUid();
            return callingUid != Process.myUid() && isThirdParty(callingUid);
        }

        private static boolean isSettingsProvider(Object provider, Object providerInfo) {
            if (SETTINGS_PROVIDER.equals(provider.getClass().getName())) return true;
            if (!(providerInfo instanceof ProviderInfo)) return false;
            String authority = ((ProviderInfo) providerInfo).authority;
            if (authority == null) return false;
            if ("settings".equals(authority)) return true;
            for (String part : authority.split(";")) {
                if ("settings".equals(part.trim())) return true;
            }
            return false;
        }

        private static void installUsbBroadcastPlane(ClassLoader loader) {
            Class<?> ctxImpl = findClassIfExists(loader, "android.app.ContextImpl");
            if (ctxImpl == null) return;
            XposedInterface.Hooker usbHook = chain -> {
                if (readBool(KEY_HIDE_DEV_USB_DEBUG, false)) {
                    Object arg = chain.getArg(0);
                    if (arg instanceof Intent) {
                        Intent intent = (Intent) arg;
                        if (ACTION_USB_STATE.equals(intent.getAction()) && intent.getBooleanExtra(EXTRA_ADB, false)) {
                            intent.putExtra(EXTRA_ADB, false);
                        }
                    }
                }
                return chain.proceed();
            };
            hookAllByName(ctxImpl, "sendStickyBroadcastAsUser", usbHook);
            hookAllByName(ctxImpl, "sendStickyBroadcast", usbHook);
        }

        private static void installProviderHooks(Class<?> providerClazz) {
            for (Class<?> c = providerClazz; c != null && !"android.content.ContentProvider".equals(c.getName()); c = c.getSuperclass()) {
                hookAllByName(c, "appendSettingToCursor", chain -> {
                    if (sMaskDepth.get()[0] <= 0) return chain.proceed();
                    Object settingObj = chain.getArg(1);
                    if (settingObj == null) return chain.proceed();
                    SettingsMask.Rule rule = SettingsMask.ruleOf(readSettingName(settingObj));
                    if (rule == null) return chain.proceed();
                    if (rule.absent() || writeMaskedRow(chain.getArg(0), settingObj, rule.value())) {
                        return null;
                    }
                    return chain.proceed();
                });

                hookAllByName(c, "query", chain -> {
                    if (!readBool(KEY_HIDE_DEV_USB_DEBUG, false) || !shouldMaskCaller()) {
                        return chain.proceed();
                    }
                    sMaskDepth.get()[0]++;
                    Object result;
                    try {
                        result = chain.proceed();
                    } finally {
                        if (sMaskDepth.get()[0] > 0) sMaskDepth.get()[0]--;
                    }
                    if (!(result instanceof Cursor)) return result;
                    Cursor cursor = (Cursor) result;
                    Object arg0 = chain.getArg(0);
                    if (!(arg0 instanceof Uri)) return cursor;
                    Uri uri = (Uri) arg0;
                    try {
                        Map<String, SettingsMask.Rule> rules = SettingsMask.rulesOf(uri);
                        if (rules != null && !rules.isEmpty()) {
                            Cursor masked = SettingsMask.maskRows(cursor, rules, SettingsMask.keyOf(uri));
                            if (masked != cursor) cursor.close();
                            return masked;
                        }
                    } catch (Throwable ignored) {
                    }
                    return cursor;
                });

                for (Method m : c.getDeclaredMethods()) {
                    if (!"call".equals(m.getName()) || m.getParameterCount() < 2) continue;
                    final int methodIndex = m.getParameterCount() >= 4 ? 1 : 0;
                    try {
                        XposedBridge.hookChain(m, chain -> {
                            if (!readBool(KEY_HIDE_DEV_USB_DEBUG, false)) return chain.proceed();
                            Object methodArg = chain.getArg(methodIndex);
                            if (!(methodArg instanceof String)) return chain.proceed();
                            String callMethod = (String) methodArg;
                            if (!callMethod.startsWith("GET_") && !callMethod.startsWith("LIST_")) {
                                return chain.proceed();
                            }
                            if (!shouldMaskCaller()) return chain.proceed();
                            Object keyArg = chain.getArg(methodIndex + 1);
                            String keyName = keyArg instanceof String ? (String) keyArg : null;
                            sMaskDepth.get()[0]++;
                            Object result;
                            try {
                                result = chain.proceed();
                            } finally {
                                if (sMaskDepth.get()[0] > 0) sMaskDepth.get()[0]--;
                            }
                            try {
                                return SettingsMask.maskCallResult(callMethod, keyName, result);
                            } catch (Throwable ignored) {
                                return result;
                            }
                        });
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        private static void installContentEventPlane(ClassLoader loader) {
            Class<?> contentService = findClassIfExists(loader, "com.android.server.content.ContentService");
            if (contentService == null) return;
            if (Build.VERSION.SDK_INT < 30) {
                hookAllByName(contentService, "registerContentObserver", chain -> {
                    if (readBool(KEY_HIDE_DEV_USB_DEBUG, false)) {
                        Object arg0 = chain.getArg(0);
                        if (arg0 instanceof Uri && SettingsMask.maskedTableOf((Uri) arg0) != null && shouldMaskCaller()) {
                            return null;
                        }
                    }
                    return chain.proceed();
                });
                return;
            }

            Class<?> collector = findClassIfExists(loader, "com.android.server.content.ContentService$ObserverCollector");
            if (collector == null) return;
            int hookedCollector = 0;
            for (Method m : collector.getDeclaredMethods()) {
                if (!"collect".equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                int obsIdx = -1;
                int uriIdx = -1;
                for (int i = 0; i < pt.length; i++) {
                    if (obsIdx < 0 && pt[i].getName().endsWith("IContentObserver")) obsIdx = i;
                    else if (uriIdx < 0 && Uri.class.isAssignableFrom(pt[i])) uriIdx = i;
                }
                if (obsIdx < 0 || uriIdx < 0) continue;
                int uidIdx = -1;
                for (int i = obsIdx + 1; i < pt.length; i++) {
                    if (pt[i] == int.class) {
                        uidIdx = i;
                        break;
                    }
                }
                if (uidIdx < 0) continue;
                final int finalUriIdx = uriIdx;
                final int finalUidIdx = uidIdx;
                try {
                    XposedBridge.hookChain(m, chain -> {
                        if (readBool(KEY_HIDE_DEV_USB_DEBUG, false)) {
                            Object uriObj = chain.getArg(finalUriIdx);
                            Object uidObj = chain.getArg(finalUidIdx);
                            if (uriObj instanceof Uri && uidObj instanceof Integer
                                    && isThirdParty((Integer) uidObj)
                                    && shouldDropNotify((Uri) uriObj)) {
                                return null;
                            }
                        }
                        return chain.proceed();
                    });
                    hookedCollector++;
                } catch (Throwable ignored) {
                }
            }
            if (hookedCollector > 0) {
                hookAllByName(contentService, "notifyChange", chain -> {
                    Boolean prev = sNotifyFromThirdParty.get();
                    sNotifyFromThirdParty.set(shouldMaskCaller());
                    try {
                        return chain.proceed();
                    } finally {
                        if (prev == null) sNotifyFromThirdParty.remove();
                        else sNotifyFromThirdParty.set(prev);
                    }
                });
            }
        }

        private static boolean shouldDropNotify(Uri uri) {
            String maskedTable = SettingsMask.maskedTableOf(uri);
            String tableRoot = maskedTable == null ? SettingsMask.tableRootOf(uri) : null;
            if ((maskedTable == null && tableRoot == null) || Boolean.TRUE.equals(sNotifyFromThirdParty.get())) {
                return false;
            }
            PendingNotify pending = sPendingNotify.get();
            if (maskedTable != null) {
                pending.at = SystemClock.uptimeMillis();
                pending.table = maskedTable;
                return true;
            }
            return tableRoot.equals(pending.table) && (SystemClock.uptimeMillis() - pending.at) <= PAIRING_WINDOW_MS;
        }

        private static String readSettingName(Object settingObj) {
            try {
                Class<?> cls = settingObj.getClass();
                Method m = sSettingNameMethod;
                if (m == null || sSettingNameOwner != cls) {
                    m = null;
                    for (Method dm : cls.getDeclaredMethods()) {
                        if ("getName".equals(dm.getName()) && dm.getParameterCount() == 0) {
                            dm.setAccessible(true);
                            m = dm;
                            break;
                        }
                    }
                    if (m == null) return null;
                    sSettingNameMethod = m;
                    sSettingNameOwner = cls;
                }
                return (String) m.invoke(settingObj);
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static boolean writeMaskedRow(Object cursorObj, Object settingObj, String value) {
            if (!(cursorObj instanceof MatrixCursor) || settingObj == null) return false;
            Class<?> cls = settingObj.getClass();
            if (sRowOwner != cls || sRowId == null || sRowIsNull == null) {
                try {
                    Method id = cls.getDeclaredMethod("getId");
                    Method isNull = cls.getDeclaredMethod("isNull");
                    id.setAccessible(true);
                    isNull.setAccessible(true);
                    Method preserved = null;
                    try {
                        preserved = cls.getDeclaredMethod("isValuePreservedInRestore");
                        preserved.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                    sRowId = id;
                    sRowIsNull = isNull;
                    sRowPreserved = preserved;
                    sRowOwner = cls;
                } catch (Throwable ignored) {
                    return false;
                }
            }
            try {
                if (Boolean.TRUE.equals(sRowIsNull.invoke(settingObj))) return false;
                String name = readSettingName(settingObj);
                Object idVal = sRowId.invoke(settingObj);
                if (name == null || idVal == null) return false;
                String idStr = String.valueOf(idVal);
                MatrixCursor mc = (MatrixCursor) cursorObj;
                String[] cols = mc.getColumnNames();
                String[] row = new String[cols.length];
                for (int i = 0; i < cols.length; i++) {
                    switch (cols[i]) {
                        case "_id":
                            row[i] = idStr;
                            break;
                        case "name":
                            row[i] = name;
                            break;
                        case "value":
                            row[i] = value;
                            break;
                        case "is_preserved_in_restore":
                            if (sRowPreserved == null) return false;
                            row[i] = String.valueOf(sRowPreserved.invoke(settingObj));
                            break;
                        default:
                            row[i] = null;
                            break;
                    }
                }
                mc.addRow(row);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    private static final class SettingsMask {
        private static final String AUTHORITY = "settings";
        private static final String BUNDLE_LIST = "result_settings_list";
        private static final String GEN_INDEX = "_generation_index";
        private static final String GEN_TRACK = "_track_generation";
        private static final String GEN_VALUE = "_generation";

        private static final Map<String, Rule> GLOBAL;
        private static final Map<String, Rule> SECURE;
        private static final Map<String, Rule> SYSTEM;
        private static final Map<String, Rule> ALL;
        private static Object sFakeStore;
        private static boolean sFakeStoreUnavailable;

        static final class Rule {
            static final Rule ABSENT = new Rule(null);
            private final String value;

            private Rule(String value) {
                this.value = value;
            }

            static Rule present(String value) {
                return new Rule(value);
            }

            boolean absent() {
                return value == null;
            }

            String value() {
                return value;
            }
        }

        static {
            Map<String, Rule> g = new LinkedHashMap<>(32);
            g.put("development_settings_enabled", Rule.ABSENT);
            g.put("adb_enabled", Rule.ABSENT);
            g.put("adb_wifi_enabled", Rule.ABSENT);
            g.put("verifier_verify_adb_installs", Rule.ABSENT);
            g.put("debug_view_attributes", Rule.ABSENT);
            g.put("debug_app", Rule.ABSENT);
            g.put("wait_for_debugger", Rule.ABSENT);
            g.put("debug.force_rtl", Rule.ABSENT);
            g.put("always_finish_activities", Rule.ABSENT);
            g.put("overlay_display_devices", Rule.ABSENT);
            g.put("force_resizable_activities", Rule.ABSENT);
            g.put("enable_freeform_support", Rule.ABSENT);
            g.put("force_desktop_mode_on_external_displays", Rule.ABSENT);
            g.put("enable_gpu_debug_layers", Rule.ABSENT);
            g.put("animator_duration_scale", Rule.present("1.0"));
            g.put("transition_animation_scale", Rule.present("1.0"));
            g.put("window_animation_scale", Rule.present("1.0"));
            g.put("stay_on_while_plugged_in", Rule.present("0"));
            GLOBAL = Collections.unmodifiableMap(g);

            Map<String, Rule> sec = new LinkedHashMap<>(8);
            sec.put("mock_location", Rule.present("0"));
            sec.put("anr_show_background", Rule.ABSENT);
            sec.put("show_first_crash_dialog_dev_option", Rule.ABSENT);
            SECURE = Collections.unmodifiableMap(sec);

            Map<String, Rule> sys = new LinkedHashMap<>(4);
            sys.put("show_touches", Rule.ABSENT);
            sys.put("pointer_location", Rule.ABSENT);
            SYSTEM = Collections.unmodifiableMap(sys);

            Map<String, Rule> all = new LinkedHashMap<>(g.size() + sec.size() + sys.size());
            all.putAll(g);
            all.putAll(sec);
            all.putAll(sys);
            ALL = Collections.unmodifiableMap(all);
        }

        static Map<String, Rule> forTable(String table) {
            if (table == null) return null;
            switch (table.toLowerCase(Locale.ROOT)) {
                case "global": return GLOBAL;
                case "secure": return SECURE;
                case "system": return SYSTEM;
                default: return null;
            }
        }

        static Map<String, Rule> rulesOf(Uri uri) {
            if (uri == null || !AUTHORITY.equals(uri.getAuthority())) return null;
            String path = uri.getPath();
            if (path == null) return null;
            if (path.startsWith("/global/") || "/global".equals(path)) return GLOBAL;
            if (path.startsWith("/secure/") || "/secure".equals(path)) return SECURE;
            if (path.startsWith("/system/") || "/system".equals(path)) return SYSTEM;
            return null;
        }

        static String keyOf(Uri uri) {
            if (uri == null || !AUTHORITY.equals(uri.getAuthority())) return null;
            String path = uri.getPath();
            if (path == null) return null;
            int idx = path.indexOf('/', 1);
            if (idx < 0 || idx + 1 >= path.length()) return null;
            int next = path.indexOf('/', idx + 1);
            return next < 0 ? path.substring(idx + 1) : path.substring(idx + 1, next);
        }

        static Rule ruleOf(String key) {
            return key == null ? null : ALL.get(key);
        }

        static String maskedTableOf(Uri uri) {
            if (uri == null || !AUTHORITY.equals(uri.getAuthority())) return null;
            String path = uri.getPath();
            if (path == null) return null;
            if (path.startsWith("/global/") && GLOBAL.containsKey(path.substring(8))) return "global";
            if (path.startsWith("/secure/") && SECURE.containsKey(path.substring(8))) return "secure";
            if (path.startsWith("/system/") && SYSTEM.containsKey(path.substring(8))) return "system";
            return null;
        }

        static String tableRootOf(Uri uri) {
            if (uri == null || !AUTHORITY.equals(uri.getAuthority())) return null;
            String path = uri.getPath();
            if ("/global".equals(path)) return "global";
            if ("/secure".equals(path)) return "secure";
            if ("/system".equals(path)) return "system";
            return null;
        }

        static Object maskCallResult(String callMethod, String keyName, Object result) {
            boolean isList;
            String table;
            if (callMethod.startsWith("GET_")) {
                table = callMethod.substring(4);
                isList = false;
            } else if (callMethod.startsWith("LIST_")) {
                table = callMethod.substring(5);
                isList = true;
            } else {
                return result;
            }
            Map<String, Rule> rules = forTable(table);
            if (rules == null || rules.isEmpty()) return result;
            if (isList) {
                return result instanceof Bundle ? maskCallList((Bundle) result, rules) : result;
            }
            Rule rule = ruleOf(keyName);
            if (rule == null) return result;
            Bundle out = result instanceof Bundle ? new Bundle((Bundle) result) : new Bundle();
            out.putString("value", rule.absent() ? null : rule.value());
            normalizeGeneration(out);
            return out;
        }

        private static void normalizeGeneration(Bundle bundle) {
            if (!bundle.containsKey(GEN_VALUE)) return;
            Object fakeStore = fakeStore();
            if (fakeStore == null) {
                bundle.remove(GEN_TRACK);
                bundle.remove(GEN_INDEX);
                bundle.remove(GEN_VALUE);
            } else {
                if (bundle.containsKey(GEN_TRACK)) {
                    bundle.putParcelable(GEN_TRACK, (Parcelable) fakeStore);
                }
                bundle.putInt(GEN_VALUE, 0);
            }
        }

        private static synchronized Object fakeStore() {
            if (sFakeStore != null || sFakeStoreUnavailable) return sFakeStore;
            try {
                Class<?> cls = Class.forName("android.os.MemoryIntArray");
                int maxSize = (Integer) cls.getMethod("getMaxSize").invoke(null);
                sFakeStore = cls.getConstructor(int.class).newInstance(maxSize);
            } catch (Throwable ignored) {
                sFakeStoreUnavailable = true;
            }
            return sFakeStore;
        }

        private static Bundle maskCallList(Bundle bundle, Map<String, Rule> rules) {
            ArrayList<String> list = bundle.getStringArrayList(BUNDLE_LIST);
            if (list == null || list.isEmpty()) return bundle;
            boolean dirty = false;
            for (String item : list) {
                int eq = item == null ? -1 : item.indexOf('=');
                Rule rule = eq > 0 ? rules.get(item.substring(0, eq)) : null;
                if (rule != null && (rule.absent() || !rule.value().equals(item.substring(eq + 1)))) {
                    dirty = true;
                    break;
                }
            }
            if (!dirty) return bundle;
            ArrayList<String> filtered = new ArrayList<>(list.size());
            for (String item : list) {
                int eq = item == null ? -1 : item.indexOf('=');
                Rule rule = eq > 0 ? rules.get(item.substring(0, eq)) : null;
                if (rule == null) {
                    filtered.add(item);
                } else if (!rule.absent()) {
                    filtered.add(item.substring(0, eq) + "=" + rule.value());
                }
            }
            Bundle out = new Bundle(bundle);
            out.putStringArrayList(BUNDLE_LIST, filtered);
            return out;
        }

        static Cursor maskRows(Cursor cursor, Map<String, Rule> rules, String singleKey) {
            int count = cursor.getCount();
            int pos = cursor.getPosition();
            int nameCol = cursor.getColumnIndex("name");
            int valCol = cursor.getColumnIndex("value");
            if (nameCol < 0) {
                Rule rule = singleKey != null ? rules.get(singleKey) : null;
                if (rule == null) return cursor;
                cursor.moveToPosition(pos);
                return rewriteAll(cursor, rule, valCol);
            }
            int[] hitRows = null;
            Rule[] hitRules = null;
            int hits = 0;
            int removed = 0;
            for (int i = 0; i < count && cursor.moveToPosition(i); i++) {
                Rule rule = rules.get(cursor.getString(nameCol));
                if (rule != null && (rule.absent() || (valCol >= 0 && !rule.value().equals(cursor.getString(valCol))))) {
                    if (hitRows == null) {
                        hitRows = new int[4];
                        hitRules = new Rule[4];
                    } else if (hits == hitRows.length) {
                        hitRows = Arrays.copyOf(hitRows, hits << 1);
                        hitRules = Arrays.copyOf(hitRules, hits << 1);
                    }
                    hitRows[hits] = i;
                    hitRules[hits] = rule;
                    hits++;
                    if (rule.absent()) removed++;
                }
            }
            cursor.moveToPosition(pos);
            if (hits == 0) return cursor;

            String[] cols = cursor.getColumnNames();
            MatrixCursor out = new MatrixCursor(cols, Math.max(count - removed, 0));
            int hitIdx = 0;
            for (int i = 0; i < count && cursor.moveToPosition(i); i++) {
                Rule matched = null;
                if (hitIdx < hits && hitRows[hitIdx] == i) {
                    matched = hitRules[hitIdx++];
                    if (matched.absent()) continue;
                }
                Object[] row = new Object[cols.length];
                for (int c = 0; c < cols.length; c++) {
                    row[c] = (c == valCol && matched != null) ? matched.value() : readColumn(cursor, c);
                }
                out.addRow(row);
            }
            cursor.moveToPosition(pos);
            copyExtras(cursor, out);
            return out;
        }

        private static Cursor rewriteAll(Cursor cursor, Rule rule, int valCol) {
            String[] cols = cursor.getColumnNames();
            if (rule.absent()) {
                MatrixCursor empty = new MatrixCursor(cols, 0);
                copyExtras(cursor, empty);
                return empty;
            }
            int count = cursor.getCount();
            if (valCol < 0 || count == 0) return cursor;
            MatrixCursor out = new MatrixCursor(cols, count);
            for (int i = 0; i < count && cursor.moveToPosition(i); i++) {
                Object[] row = new Object[cols.length];
                for (int c = 0; c < cols.length; c++) {
                    row[c] = c == valCol ? rule.value() : readColumn(cursor, c);
                }
                out.addRow(row);
            }
            copyExtras(cursor, out);
            return out;
        }

        private static void copyExtras(Cursor src, MatrixCursor dst) {
            try {
                Bundle extras = src.getExtras();
                if (extras != null) dst.setExtras(extras);
            } catch (Throwable ignored) {
            }
        }

        private static Object readColumn(Cursor cursor, int col) {
            switch (cursor.getType(col)) {
                case Cursor.FIELD_TYPE_NULL: return null;
                case Cursor.FIELD_TYPE_INTEGER: return cursor.getLong(col);
                case Cursor.FIELD_TYPE_FLOAT: return cursor.getDouble(col);
                case Cursor.FIELD_TYPE_BLOB: return cursor.getBlob(col);
                default: return cursor.getString(col);
            }
        }
    }
}
