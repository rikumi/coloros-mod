package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBoolCached;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.view.SurfaceControl;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;

import com.rikumi.colorosmod.AppNavigationSettings;
import com.rikumi.colorosmod.XposedInit;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedHelpers;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Drives ColorOS 17's native SurfaceFlinger navigation-bar color-pick fill directly from
 * {@code system_server}, without injecting into any third-party application process.
 *
 * <p>For selected apps whose window skipped ColorOS's client-side pick-fill (e.g. due to
 * {@code EdgeToEdgeEnforced} or {@code app already adapt nav bar bg}), this attaches the
 * native {@code DecorNavBarBg-OverlayLayer} buffer child directly under the window's client
 * {@code VRI-} {@link SurfaceControl} with {@code metadata(105, 1)} ({@code forceFillOverlayer=1}),
 * so SurfaceFlinger's {@code OplusColorPickFill} GPU pipeline samples and fills the navigation
 * bar background natively, while {@code DisplayPolicy} clears the opaque nav-bar flag.
 */
public final class AppNavigationHooks {
    private static final String LAYER_NAME = "DecorNavBarBg-OverlayLayer";
    private static final String DISPLAY_POLICY = "com.android.server.wm.DisplayPolicy";
    private static final String DISPLAY_POLICY_EXT = "com.android.server.wm.DisplayPolicyExtImpl";
    private static final String WINDOW_STATE = "com.android.server.wm.WindowState";
    private static final String NAV_BAR_BG_SERVER = "com.android.server.wm.OplusNavBarBgSystemServer";

    private static final String KEY_GLOBAL_ENABLE_ALL_THIRDAPP = "global_enable_all_thirdapp";
    private static final String KEY_NAVBAR_APPLICATION_NAME = "navbar_application_name";
    private static final String KEY_ACTIVITY_BLACK_LIST = "activity_black_list";
    private static final String KEY_IS_IME_PKG = "is_ime_pkg";

    private static final int META_FRAME_RATE = 101;
    private static final int META_FULLSCREEN_VARIANCE = 102;
    private static final int META_VARIANCE = 103;
    private static final int META_FORCE_FILL_OVERLAYER = 105;
    private static final int META_FILL_TOP_EXTEND_PX = 106;
    private static final int META_MAX_PICK_LAYERS = 107;

    private static final int DEFAULT_FRAME_RATE = 0;
    private static final int DEFAULT_FULLSCREEN_VARIANCE = 100;
    private static final int DEFAULT_VARIANCE = 25;
    private static final int DEFAULT_MAX_PICK_LAYERS = 5;
    // HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE (0x100) | USAGE_COMPOSER_OVERLAY (0x800)
    private static final long BUFFER_USAGE = 2304L;
    private static final long BUFFER_CLOSE_DELAY_MS = 200L;

    private static volatile boolean hooksInstalled;
    private static volatile boolean closed;
    private static volatile Settings settings = new Settings(false, Collections.emptySet());

    private static HandlerThread workerThread;
    private static Handler workerHandler;

    private static Class<?> navBarBgServerClass;
    private static Method getNavBarBgInstance;
    private static Method isGestureModeMethod;
    private static Method isNavbarHandleHideMethod;
    private static Method isGameModeMethod;

    private static Constructor<SurfaceControl> copySurfaceCtor;
    private static Method isSameSurfaceMethod;
    private static Method setBufferMethod;
    private static Method setBufferSizeMethod;
    private static Method setTrustedOverlayMethod;
    private static Method setMetadataMethod;

    // Guarded by activeLock. Holds WindowState instances currently backed by our native overlay.
    private static final Object activeLock = new Object();
    private static final Map<Object, Boolean> activeWindows = new IdentityHashMap<>();

    // Accessed only on workerThread.
    private static final Map<Object, OverlayEntry> overlays = new IdentityHashMap<>();

    private AppNavigationHooks() {}

    public static synchronized void hookSystemServer(ClassLoader loader) {
        if (Build.VERSION.SDK_INT < 30 || loader == null) return;
        closed = false;
        refreshSettings();
        ensureWorker();
        if (hooksInstalled) return;
        try {
            resolveReflection(loader);

            Class<?> windowStateClass = XposedHelpers.findClass(WINDOW_STATE, loader);
            Class<?> displayPolicyClass = XposedHelpers.findClass(DISPLAY_POLICY, loader);

            XposedHelpers.findAndHookDeclaredMethod(displayPolicyClass, "updateSystemBarsLw",
                    windowStateClass, int.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (closed) return;
                            try {
                                evaluateDisplayPolicy(param.thisObject, param.args[0]);
                            } catch (Throwable error) {
                                log("AppNavigationHooks evaluateDisplayPolicy failed: " + error);
                            }
                        }
                    });

            XposedHelpers.findAndHookDeclaredMethod(displayPolicyClass,
                    "drawsBarBackgroundInActivityRecord", windowStateClass, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(param.getResult())) return;
                            if (isManagedActiveWindow(param.args[0])) {
                                param.setResult(true);
                            }
                        }
                    });

            Class<?> displayPolicyExtClass = XposedHelpers.findClassIfExists(DISPLAY_POLICY_EXT, loader);
            if (displayPolicyExtClass != null) {
                XposedHelpers.findAndHookDeclaredMethod(displayPolicyExtClass,
                        "configureDecorNavBarBgOpacity", windowStateClass, int.class, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (!(param.getResult() instanceof Integer appearance)) return;
                                if ((appearance & 2) != 0 && isManagedActiveWindow(param.args[0])) {
                                    param.setResult(appearance & ~2);
                                }
                            }
                        });
            }

            XposedHelpers.findAndHookDeclaredMethod(windowStateClass, "destroySurfaceUnchecked",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            deactivateWindow(param.thisObject);
                        }
                    });

            XposedHelpers.findAndHookDeclaredMethod(windowStateClass, "removeImmediately",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            deactivateWindow(param.thisObject);
                        }
                    });

            try {
                XposedHelpers.findAndHookDeclaredMethod(windowStateClass, "setClientSurface",
                        SurfaceControl.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Object win = param.thisObject;
                                SurfaceControl incoming = (SurfaceControl) param.args[0];
                                if (incoming == null || !incoming.isValid()) {
                                    deactivateWindow(win);
                                } else {
                                    SurfaceControl existing = getClientSurface(win);
                                    if (existing != null && !sameSurface(existing, incoming)) {
                                        deactivateWindow(win);
                                    }
                                }
                            }
                        });
            } catch (Throwable ignored) {
                // Older Android versions do not have WindowState#setClientSurface.
            }

            if (navBarBgServerClass != null) {
                try {
                    Class<?> wpcClass = XposedHelpers.findClass(
                            "com.android.server.wm.WindowProcessController", loader);
                    XposedHelpers.findAndHookDeclaredMethod(navBarBgServerClass, "preBindApplicationInfo",
                            wpcClass, Bundle.class, Context.class, new XC_MethodHook() {
                                @Override
                                protected void afterHookedMethod(MethodHookParam param) {
                                    Settings current = settings;
                                    if (!current.enabled || param.args[0] == null
                                            || !(param.args[1] instanceof Bundle bundle)) {
                                        return;
                                    }
                                    if (bundle.getBoolean(KEY_IS_IME_PKG, false)) return;
                                    Object appInfoObj = XposedHelpers.getObjectField(param.args[0], "mInfo");
                                    if (!(appInfoObj instanceof ApplicationInfo info)) return;
                                    String pkg = info.packageName;
                                    if (pkg == null || !current.packages.contains(pkg)) return;
                                    bundle.putBoolean(KEY_GLOBAL_ENABLE_ALL_THIRDAPP, true);
                                    bundle.putString(KEY_NAVBAR_APPLICATION_NAME, pkg);
                                    bundle.putString(KEY_ACTIVITY_BLACK_LIST, "");
                                }
                            });
                } catch (Throwable error) {
                    log("AppNavigationHooks preBindApplicationInfo hook skipped: " + error);
                }
            }

            hooksInstalled = true;
            log("HOOK OK system_server native SurfaceFlinger navigation color-pick fill");
        } catch (Throwable error) {
            log("HOOK FAIL system_server native SurfaceFlinger navigation color-pick fill: " + error);
        }
    }

    public static void onSettingsChanged() {
        Settings previous = settings;
        refreshSettings();
        Settings current = settings;
        if (!current.enabled) {
            deactivateAllWindows();
        } else if (!previous.packages.equals(current.packages)) {
            pruneDeselectedWindows(current.packages);
        }
    }

    public static synchronized void cleanupForHotReload() {
        closed = true;
        synchronized (activeLock) {
            activeWindows.clear();
        }
        Handler handler = workerHandler;
        HandlerThread thread = workerThread;
        workerHandler = null;
        workerThread = null;
        if (handler != null) {
            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            handler.post(() -> {
                try {
                    removeAllOverlaysOnWorker();
                } finally {
                    latch.countDown();
                }
            });
            try {
                latch.await(1000, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        if (thread != null) {
            thread.quitSafely();
        }
    }

    private static void ensureWorker() {
        if (workerThread != null && workerThread.isAlive() && workerHandler != null) return;
        workerThread = new HandlerThread("ColorOSMod-NavBgOverlay", Process.THREAD_PRIORITY_DISPLAY);
        workerThread.start();
        workerHandler = new Handler(workerThread.getLooper());
    }

    private static void resolveReflection(ClassLoader loader) throws ReflectiveOperationException {
        copySurfaceCtor = SurfaceControl.class.getConstructor(SurfaceControl.class, String.class);
        isSameSurfaceMethod = SurfaceControl.class.getMethod("isSameSurface", SurfaceControl.class);
        Class<?> tx = SurfaceControl.Transaction.class;
        setBufferMethod = tx.getMethod("setBuffer", SurfaceControl.class, HardwareBuffer.class);
        setBufferSizeMethod = tx.getMethod("setBufferSize", SurfaceControl.class, int.class, int.class);
        setTrustedOverlayMethod = tx.getMethod("setTrustedOverlay", SurfaceControl.class, boolean.class);
        setMetadataMethod = tx.getMethod("setMetadata", SurfaceControl.class, int.class, int.class);

        navBarBgServerClass = XposedHelpers.findClassIfExists(NAV_BAR_BG_SERVER, loader);
        if (navBarBgServerClass != null) {
            getNavBarBgInstance = navBarBgServerClass.getMethod("getInstance");
            isGestureModeMethod = navBarBgServerClass.getMethod("isGestureMode");
            isNavbarHandleHideMethod = navBarBgServerClass.getMethod("isNavbarHandleHide");
            isGameModeMethod = navBarBgServerClass.getMethod("isGameMode", String.class);
        }
    }

    private static void refreshSettings() {
        Set<String> selected = new HashSet<>(XposedInit.navigationApplications());
        settings = new Settings(
                readBoolCached(AppNavigationSettings.ENABLED, false),
                Collections.unmodifiableSet(selected));
    }

    private static boolean isManagedActiveWindow(Object win) {
        if (win == null || !settings.enabled) return false;
        synchronized (activeLock) {
            return Boolean.TRUE.equals(activeWindows.get(win));
        }
    }

    private static void evaluateDisplayPolicy(Object displayPolicy, Object controllingWin) {
        Settings current = settings;
        if (!current.enabled) {
            deactivateAllWindows();
            return;
        }
        Object candidate = null;
        try {
            candidate = XposedHelpers.getObjectField(displayPolicy, "mNavBarBackgroundWindowCandidate");
        } catch (Throwable ignored) {}
        if (candidate == null) candidate = controllingWin;
        if (candidate == null) return;

        String pkg = safeOwningPackage(candidate);
        boolean packageSelected = pkg != null && current.packages.contains(pkg);
        if (!packageSelected) {
            // Do not immediately tear down another app's cached card overlay when switching
            // to Launcher/Recents; only tear down if this specific window was previously managed.
            deactivateWindowIfManaged(candidate);
            return;
        }

        WindowManager.LayoutParams attrs = safeLayoutParams(candidate);
        if (attrs == null) {
            deactivateWindowIfManaged(candidate);
            return;
        }
        boolean nativeSupportColorPickFill = readSupportColorPickFill(attrs);
        boolean deviceSupported = isDeviceColorPickSupported();
        boolean gestureMode = queryGestureMode();
        boolean handleHidden = queryNavbarHandleHidden();
        boolean gameMode = queryGameMode(pkg);
        boolean hasBottomNav = safeBooleanField(displayPolicy, "mHasBottomNavigationBar", true);
        boolean imeVisible = isImeVisible(displayPolicy);
        boolean visible = isWindowVisible(candidate);
        int windowingMode = safeWindowingMode(candidate);
        boolean navRequestedVisible = isNavBarRequestedVisible(candidate);

        NavBarInset navInset = readNavBarInset(candidate, displayPolicy);
        Rect winFrame = safeRectCall(candidate, "getFrame");
        Rect winBounds = safeRectCall(candidate, "getBounds");
        Rect appBounds = safeAppBounds(candidate);

        boolean eligible = AppNavigationDecision.isEligibleWindow(
                current.enabled,
                true,
                nativeSupportColorPickFill,
                deviceSupported,
                gestureMode,
                handleHidden,
                gameMode,
                hasBottomNav,
                imeVisible,
                visible,
                attrs.type,
                windowingMode,
                navRequestedVisible,
                navInset.visible,
                navInset.height,
                appBounds,
                winBounds,
                winFrame);

        if (!eligible) {
            deactivateWindowIfManaged(candidate);
            return;
        }

        SurfaceControl clientSurface = getClientSurface(candidate);
        if (clientSurface == null || !clientSurface.isValid()) {
            deactivateWindowIfManaged(candidate);
            return;
        }

        Rect surfaceInsets = readSurfaceInsets(attrs);
        Rect crop = AppNavigationDecision.computeOverlayCrop(winBounds, winFrame, surfaceInsets, navInset.height);
        if (crop.isEmpty()) {
            deactivateWindowIfManaged(candidate);
            return;
        }

        SurfaceControl parentCopy;
        try {
            parentCopy = copySurfaceCtor.newInstance(clientSurface, "ColorOSMod-NavBgParent");
        } catch (Throwable error) {
            log("AppNavigationHooks copy parent surface failed: " + error);
            deactivateWindowIfManaged(candidate);
            return;
        }

        synchronized (activeLock) {
            activeWindows.put(candidate, Boolean.TRUE);
        }
        Handler handler = workerHandler;
        if (handler == null || closed) {
            parentCopy.release();
            return;
        }
        final Object targetWin = candidate;
        final Rect targetCrop = new Rect(crop);
        handler.post(() -> {
            if (closed || !isManagedActiveWindow(targetWin)) {
                parentCopy.release();
                return;
            }
            applyOverlayOnWorker(targetWin, parentCopy, targetCrop);
        });
    }

    private static void applyOverlayOnWorker(Object win, SurfaceControl parentCopy, Rect crop) {
        try {
            if (!parentCopy.isValid()) return;
            OverlayEntry entry = overlays.get(win);
            boolean sameParent = entry != null && entry.parent != null && entry.parent.isValid()
                    && sameSurface(entry.parent, parentCopy);
            if (entry != null && sameParent && entry.crop.equals(crop)
                    && entry.layer != null && entry.layer.isValid()) {
                return;
            }

            int width = crop.width();
            int height = crop.height();
            if (width <= 0 || height <= 0) {
                removeOverlayEntryOnWorker(win);
                return;
            }

            HardwareBuffer newBuffer = HardwareBuffer.create(width, height,
                    HardwareBuffer.RGBA_8888, 1, BUFFER_USAGE);

            if (entry == null || entry.layer == null || !entry.layer.isValid() || !sameParent) {
                removeOverlayEntryOnWorker(win);
                SurfaceControl layer = null;
                try {
                    layer = new SurfaceControl.Builder()
                            .setName(LAYER_NAME)
                            .setParent(parentCopy)
                            .setBufferSize(width, height)
                            .setOpaque(true)
                            .build();
                    try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                        setBufferMethod.invoke(t, layer, newBuffer);
                        setTrustedOverlayMethod.invoke(t, layer, true);
                        t.setPosition(layer, crop.left, crop.top);
                        applyPickFillMetadata(t, layer);
                        t.setVisibility(layer, true);
                        t.apply();
                    }
                    OverlayEntry created = new OverlayEntry(parentCopy, layer, newBuffer, crop);
                    overlays.put(win, created);
                    parentCopy = null;
                    newBuffer = null;
                    layer = null;
                } finally {
                    if (layer != null) removeLayerImmediate(layer);
                    if (newBuffer != null) newBuffer.close();
                }
            } else {
                HardwareBuffer oldBuffer = entry.buffer;
                try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                    t.reparent(entry.layer, parentCopy);
                    setBufferMethod.invoke(t, entry.layer, newBuffer);
                    setBufferSizeMethod.invoke(t, entry.layer, width, height);
                    t.setPosition(entry.layer, crop.left, crop.top);
                    applyPickFillMetadata(t, entry.layer);
                    t.setVisibility(entry.layer, true);
                    t.apply();
                } catch (Throwable error) {
                    newBuffer.close();
                    throw error;
                }
                entry.buffer = newBuffer;
                entry.crop.set(crop);
                scheduleCloseBuffer(oldBuffer);
            }
        } catch (Throwable error) {
            log("AppNavigationHooks applyOverlay failed: " + error);
            removeOverlayEntryOnWorker(win);
        } finally {
            if (parentCopy != null) parentCopy.release();
        }
    }

    private static void applyPickFillMetadata(SurfaceControl.Transaction t, SurfaceControl layer)
            throws ReflectiveOperationException {
        setMetadataMethod.invoke(t, layer, META_FRAME_RATE, DEFAULT_FRAME_RATE);
        setMetadataMethod.invoke(t, layer, META_FULLSCREEN_VARIANCE, DEFAULT_FULLSCREEN_VARIANCE);
        setMetadataMethod.invoke(t, layer, META_VARIANCE, DEFAULT_VARIANCE);
        setMetadataMethod.invoke(t, layer, META_MAX_PICK_LAYERS, DEFAULT_MAX_PICK_LAYERS);
        setMetadataMethod.invoke(t, layer, META_FORCE_FILL_OVERLAYER, 1);
        setMetadataMethod.invoke(t, layer, META_FILL_TOP_EXTEND_PX, AppNavigationDecision.CROP_HEIGHT_OFFSET_PX);
    }

    private static void deactivateWindowIfManaged(Object win) {
        if (win == null) return;
        boolean wasActive;
        synchronized (activeLock) {
            wasActive = activeWindows.remove(win) != null;
        }
        if (wasActive) {
            postRemoveWindow(win);
        }
    }

    private static void deactivateWindow(Object win) {
        if (win == null) return;
        synchronized (activeLock) {
            activeWindows.remove(win);
        }
        postRemoveWindow(win);
    }

    private static void deactivateAllWindows() {
        synchronized (activeLock) {
            activeWindows.clear();
        }
        Handler handler = workerHandler;
        if (handler != null) {
            handler.post(AppNavigationHooks::removeAllOverlaysOnWorker);
        }
    }

    private static void pruneDeselectedWindows(Set<String> allowedPackages) {
        java.util.List<Object> toRemove = new java.util.ArrayList<>();
        synchronized (activeLock) {
            Iterator<Object> it = activeWindows.keySet().iterator();
            while (it.hasNext()) {
                Object win = it.next();
                String pkg = safeOwningPackage(win);
                if (pkg == null || !allowedPackages.contains(pkg)) {
                    it.remove();
                    toRemove.add(win);
                }
            }
        }
        for (Object win : toRemove) {
            postRemoveWindow(win);
        }
    }

    private static void postRemoveWindow(Object win) {
        Handler handler = workerHandler;
        if (handler != null) {
            handler.post(() -> removeOverlayEntryOnWorker(win));
        }
    }

    private static void removeOverlayEntryOnWorker(Object win) {
        OverlayEntry entry = overlays.remove(win);
        if (entry != null) {
            disposeEntryOnWorker(entry);
        }
    }

    private static void removeAllOverlaysOnWorker() {
        if (overlays.isEmpty()) return;
        for (OverlayEntry entry : overlays.values()) {
            disposeEntryOnWorker(entry);
        }
        overlays.clear();
    }

    private static void disposeEntryOnWorker(OverlayEntry entry) {
        if (entry.layer != null) {
            removeLayerImmediate(entry.layer);
            entry.layer = null;
        }
        if (entry.parent != null) {
            entry.parent.release();
            entry.parent = null;
        }
        HardwareBuffer buffer = entry.buffer;
        entry.buffer = null;
        scheduleCloseBuffer(buffer);
    }

    private static void removeLayerImmediate(SurfaceControl layer) {
        try {
            if (layer.isValid()) {
                try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
                    t.reparent(layer, null).apply();
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                layer.release();
            } catch (Throwable ignored) {}
        }
    }

    private static void scheduleCloseBuffer(HardwareBuffer buffer) {
        if (buffer == null) return;
        Handler handler = workerHandler;
        if (handler == null || closed) {
            safeCloseBuffer(buffer);
        } else {
            handler.postDelayed(() -> safeCloseBuffer(buffer), BUFFER_CLOSE_DELAY_MS);
        }
    }

    private static void safeCloseBuffer(HardwareBuffer buffer) {
        try {
            buffer.close();
        } catch (Throwable ignored) {}
    }

    private static boolean sameSurface(SurfaceControl a, SurfaceControl b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        try {
            return Boolean.TRUE.equals(isSameSurfaceMethod.invoke(a, b));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static SurfaceControl getClientSurface(Object win) {
        if (win == null) return null;
        try {
            Object sc = XposedHelpers.callMethod(win, "getClientViewRootSurface");
            if (sc instanceof SurfaceControl surface && surface.isValid()) {
                return surface;
            }
        } catch (Throwable ignored) {}
        try {
            Object animator = XposedHelpers.getObjectField(win, "mWinAnimator");
            if (animator != null) {
                Object sc = XposedHelpers.getObjectField(animator, "mSurfaceControl");
                if (sc instanceof SurfaceControl surface && surface.isValid()) {
                    return surface;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String safeOwningPackage(Object win) {
        try {
            return (String) XposedHelpers.callMethod(win, "getOwningPackage");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static WindowManager.LayoutParams safeLayoutParams(Object win) {
        try {
            Object attrs = XposedHelpers.getObjectField(win, "mAttrs");
            return attrs instanceof WindowManager.LayoutParams lp ? lp : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean readSupportColorPickFill(WindowManager.LayoutParams attrs) {
        try {
            return XposedHelpers.getBooleanField(attrs, "supportColorPickFill");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Rect readSurfaceInsets(WindowManager.LayoutParams attrs) {
        try {
            Object obj = XposedHelpers.getObjectField(attrs, "surfaceInsets");
            return obj instanceof Rect r ? r : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isDeviceColorPickSupported() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            return Boolean.TRUE.equals(XposedHelpers.callStaticMethod(
                    sp, "getBoolean", "persist.oplus.systemui.navbar_pick_color", false));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean queryGestureMode() {
        try {
            if (getNavBarBgInstance == null || isGestureModeMethod == null) return false;
            Object inst = getNavBarBgInstance.invoke(null);
            return inst != null && Boolean.TRUE.equals(isGestureModeMethod.invoke(inst));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean queryNavbarHandleHidden() {
        try {
            if (getNavBarBgInstance == null || isNavbarHandleHideMethod == null) return false;
            Object inst = getNavBarBgInstance.invoke(null);
            return inst != null && Boolean.TRUE.equals(isNavbarHandleHideMethod.invoke(inst));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean queryGameMode(String pkg) {
        try {
            if (getNavBarBgInstance == null || isGameModeMethod == null) return false;
            Object inst = getNavBarBgInstance.invoke(null);
            return inst != null && Boolean.TRUE.equals(isGameModeMethod.invoke(inst, pkg));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean safeBooleanField(Object target, String field, boolean fallback) {
        try {
            return XposedHelpers.getBooleanField(target, field);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static boolean isImeVisible(Object displayPolicy) {
        try {
            Object dc = XposedHelpers.getObjectField(displayPolicy, "mDisplayContent");
            if (dc == null) return false;
            Object ime = XposedHelpers.callMethod(dc, "getImeWindow");
            return ime != null && Boolean.TRUE.equals(XposedHelpers.callMethod(ime, "isVisible"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isWindowVisible(Object win) {
        try {
            boolean visible = Boolean.TRUE.equals(XposedHelpers.callMethod(win, "isVisible"));
            int viewVis = XposedHelpers.getIntField(win, "mViewVisibility");
            return visible && viewVis == View.VISIBLE;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int safeWindowingMode(Object win) {
        try {
            return ((Number) XposedHelpers.callMethod(win, "getWindowingMode")).intValue();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean isNavBarRequestedVisible(Object win) {
        if (Build.VERSION.SDK_INT < 30) return false;
        try {
            return Boolean.TRUE.equals(XposedHelpers.callMethod(
                    win, "isRequestedVisible", WindowInsets.Type.navigationBars()));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Rect safeRectCall(Object target, String method) {
        try {
            Object obj = XposedHelpers.callMethod(target, method);
            return obj instanceof Rect r ? new Rect(r) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Rect safeAppBounds(Object win) {
        try {
            Object cfg = XposedHelpers.callMethod(win, "getConfiguration");
            if (!(cfg instanceof Configuration)) return null;
            Object winCfg = XposedHelpers.getObjectField(cfg, "windowConfiguration");
            if (winCfg == null) return null;
            Object bounds = XposedHelpers.callMethod(winCfg, "getAppBounds");
            return bounds instanceof Rect r ? new Rect(r) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static NavBarInset readNavBarInset(Object win, Object displayPolicy) {
        if (Build.VERSION.SDK_INT < 30) return NavBarInset.HIDDEN;
        int navType = WindowInsets.Type.navigationBars();
        try {
            Object state = XposedHelpers.callMethod(win, "getInsetsState");
            NavBarInset inset = extractNavBarInset(state, navType);
            if (inset.height > 0) return inset;
        } catch (Throwable ignored) {}
        try {
            Object dc = XposedHelpers.getObjectField(displayPolicy, "mDisplayContent");
            if (dc != null) {
                Object controller = XposedHelpers.callMethod(dc, "getInsetsStateController");
                Object rawState = XposedHelpers.callMethod(controller, "getRawInsetsState");
                return extractNavBarInset(rawState, navType);
            }
        } catch (Throwable ignored) {}
        return NavBarInset.HIDDEN;
    }

    private static NavBarInset extractNavBarInset(Object insetsState, int navType) {
        if (insetsState == null) return NavBarInset.HIDDEN;
        try {
            int count = ((Number) XposedHelpers.callMethod(insetsState, "sourceSize")).intValue();
            int bestHeight = 0;
            boolean visible = false;
            for (int i = count - 1; i >= 0; i--) {
                Object source = XposedHelpers.callMethod(insetsState, "sourceAt", i);
                if (source == null) continue;
                int type = ((Number) XposedHelpers.callMethod(source, "getType")).intValue();
                if (type != navType) continue;
                boolean srcVisible = Boolean.TRUE.equals(XposedHelpers.callMethod(source, "isVisible"));
                Object frameObj = XposedHelpers.callMethod(source, "getFrame");
                int h = frameObj instanceof Rect r ? r.height() : 0;
                if (srcVisible && h > bestHeight) {
                    visible = true;
                    bestHeight = h;
                }
            }
            return visible && bestHeight > 0 ? new NavBarInset(true, bestHeight) : NavBarInset.HIDDEN;
        } catch (Throwable ignored) {
            return NavBarInset.HIDDEN;
        }
    }

    private static final class NavBarInset {
        static final NavBarInset HIDDEN = new NavBarInset(false, 0);
        final boolean visible;
        final int height;

        NavBarInset(boolean visible, int height) {
            this.visible = visible;
            this.height = height;
        }
    }

    private static final class OverlayEntry {
        SurfaceControl parent;
        SurfaceControl layer;
        HardwareBuffer buffer;
        final Rect crop;

        OverlayEntry(SurfaceControl parent, SurfaceControl layer, HardwareBuffer buffer, Rect crop) {
            this.parent = parent;
            this.layer = layer;
            this.buffer = buffer;
            this.crop = new Rect(crop);
        }
    }

    private static final class Settings {
        final boolean enabled;
        final Set<String> packages;

        Settings(boolean enabled, Set<String> packages) {
            this.enabled = enabled;
            this.packages = packages;
        }
    }
}
