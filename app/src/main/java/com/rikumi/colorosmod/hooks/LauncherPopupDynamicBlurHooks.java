package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.graphics.Bitmap;
import android.view.View;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.WeakHashMap;
import com.rikumi.colorosmod.xposed.*;

/** Launcher 17's inlined Bitmap and HardwareBuffer blur paths. */
final class LauncherPopupDynamicBlurHooks {
    private static final ThreadLocal<Integer> loading = new ThreadLocal<>();
    private static final ThreadLocal<Integer> delivering = new ThreadLocal<>();
    private static final WeakHashMap<Object, SourceRequest> clearCallbacks = new WeakHashMap<>();
    private static final ThreadLocal<SourceRequest> sourceRequest = new ThreadLocal<>();

    private static final class SourceRequest {
        final java.lang.ref.WeakReference<View> view;
        int pending;
        boolean loadingFinished;
        SourceRequest(View view) { this.view = new java.lang.ref.WeakReference<>(view); }
        void notifyIfReady() {
            View target = view.get();
            if (loadingFinished && pending == 0 && target != null) {
                target.post(() -> LauncherHooks.onPopupBlurSourceReady(target, this));
            }
        }
    }

    static boolean hook(XC_LoadPackage.LoadPackageParam lp) {
        if (hookOplusEffectPath(lp.classLoader)) return true;
        return hookLegacyObfuscatedPath(lp.classLoader);
    }

    /** ColorOS 17.0.2.300+: PopupBlurHelper uses public OplusEffect / OplusBlurRenderer. */
    private static boolean hookOplusEffectPath(ClassLoader loader) {
        try {
            Class<?> helper = XposedHelpers.findClass("com.android.launcher3.popup.PopupBlurHelper", loader);
            Class<?> launcher = XposedHelpers.findClass("com.android.launcher.Launcher", loader);
            Class<?> popup = XposedHelpers.findClass("com.android.launcher3.popup.PopupBlurView", loader);
            Class<?> defaults = XposedHelpers.findClass("com.oplus.effectengine.blur.OplusBlurRenderer$DefaultImpls", loader);
            Class<?> renderer = XposedHelpers.findClass("com.oplus.effectengine.blur.OplusBlurRenderer", loader);
            Class<?> callback = XposedHelpers.findClass("com.android.launcher3.popup.EffectResultCallbackImp", loader);
            Class<?> effect = XposedHelpers.findClass("com.oplus.effectengine.OplusEffect", loader);
            Class<?> cache = XposedHelpers.findClass("com.android.launcher.wallpaper.a", loader);

            Method loadMethod = helper.getDeclaredMethod("loadPopupBlurBg", launcher, popup);
            Method setParamDefault = defaults.getDeclaredMethod("setParam$default",
                    renderer, float.class, float.class, float.class, float.class, int.class, Object.class);
            Method setBlurEffect = callback.getDeclaredMethod("setBlurEffect", effect);
            Method onEffectDone = callback.getDeclaredMethod("onEffectDone", Bitmap.class);
            Method cacheGet = findMethod(cache, Bitmap.class);
            Method cachePut = findMethod(cache, void.class, Bitmap.class, boolean.class);
            if (cacheGet == null || cachePut == null) return false;

            installCoreHooks(loadMethod, setBlurEffect, onEffectDone, cacheGet, cachePut);
            XposedBridge.hookMethod(setParamDefault, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (depth(loading) == 0) return;
                    p.args[1] = 0f;
                    p.args[2] = 0f;
                    p.args[3] = 0f;
                    p.args[4] = 0f;
                }
            });
            log("HOOK OK launcher 17 popup clear sources (OplusEffect) and isolated wallpaper cache");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Launcher 17.3.12 fallback where effectengine classes were R8-obfuscated. */
    private static boolean hookLegacyObfuscatedPath(ClassLoader loader) {
        try {
            Class<?> helper = XposedHelpers.findClass("com.android.launcher3.popup.PopupBlurHelper", loader);
            Class<?> launcher = XposedHelpers.findClass("com.android.launcher.Launcher", loader);
            Class<?> popup = XposedHelpers.findClass("com.android.launcher3.popup.PopupBlurView", loader);
            Class<?> defaults = XposedHelpers.findClass("hl.a$a", loader);
            Class<?> renderer = XposedHelpers.findClass("hl.a", loader);
            Class<?> cache = XposedHelpers.findClass("com.android.launcher.wallpaper.d", loader);
            Class<?> callback = XposedHelpers.findClass("com.android.launcher3.popup.EffectResultCallbackImp", loader);
            Class<?> effect = XposedHelpers.findClass("fl.b", loader);

            Method loadMethod = helper.getDeclaredMethod("loadPopupBlurBg", launcher, popup);
            Method setParam = defaults.getDeclaredMethod("a", renderer, float.class, float.class, float.class, int.class);
            Method cacheGet = cache.getDeclaredMethod("a");
            Method cachePut = cache.getDeclaredMethod("d", Bitmap.class, boolean.class);
            Method setBlurEffect = callback.getDeclaredMethod("setBlurEffect", effect);
            Method onEffectDone = callback.getDeclaredMethod("onEffectDone", Bitmap.class);

            installCoreHooks(loadMethod, setBlurEffect, onEffectDone, cacheGet, cachePut);
            XposedBridge.hookMethod(setParam, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (depth(loading) == 0) return;
                    p.args[1] = 0f;
                    p.args[2] = 0f;
                    p.args[3] = 0f;
                }
            });
            log("HOOK OK launcher 17 popup clear sources and isolated wallpaper cache");
            return true;
        } catch (Throwable error) {
            log("launcher 17 popup source path unavailable: " + error);
            return false;
        }
    }

    private static void installCoreHooks(Method loadMethod, Method setBlurEffect,
            Method onEffectDone, Method cacheGet, Method cachePut) {
        XposedBridge.hookMethod(loadMethod, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!readBoolCached(KEY_POPUP_DYNAMIC_BLUR_ENABLED, false)) return;
                SourceRequest request = new SourceRequest((View) p.args[1]);
                p.setObjectExtra("previousPopupRequest", sourceRequest.get());
                p.setObjectExtra("popupRequest", request);
                sourceRequest.set(request);
                LauncherHooks.onPopupBlurSourceLoading((View) p.args[1], request);
                enter(p, loading);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                leave(p, loading);
                Object value = p.getObjectExtra("popupRequest");
                if (!(value instanceof SourceRequest request)) return;
                sourceRequest.set((SourceRequest) p.getObjectExtra("previousPopupRequest"));
                synchronized (clearCallbacks) {
                    request.loadingFinished = true;
                    request.notifyIfReady();
                }
            }
        });
        XposedBridge.hookMethod(cacheGet, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                // Do not start the animation from an already blurred wallpaper.
                if (depth(loading) > 0) p.setResult(null);
            }
        });
        XposedBridge.hookMethod(setBlurEffect, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (depth(loading) > 0) synchronized (clearCallbacks) {
                    SourceRequest request = sourceRequest.get();
                    if (request != null && !clearCallbacks.containsKey(p.thisObject)) {
                        clearCallbacks.put(p.thisObject, request);
                        request.pending++;
                    }
                }
            }
        });
        XposedBridge.hookMethod(onEffectDone, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                SourceRequest request;
                synchronized (clearCallbacks) { request = clearCallbacks.remove(p.thisObject); }
                p.setObjectExtra("completedPopupRequest", request);
                // Rendering completes asynchronously, possibly after switch-off.
                // Carry the request's identity rather than re-reading the switch.
                if (request != null) enter(p, delivering);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                leave(p, delivering);
                Object value = p.getObjectExtra("completedPopupRequest");
                if (value instanceof SourceRequest request) synchronized (clearCallbacks) {
                    request.pending--;
                    request.notifyIfReady();
                }
            }
        });
        XposedBridge.hookMethod(cachePut, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                // A clear popup snapshot must never replace the shared static
                // blur cache, notify its listeners, or be saved as blurred wallpaper.
                if (depth(delivering) > 0) p.setResult(null);
            }
        });
    }

    private static Method findMethod(Class<?> type, Class<?> returnType, Class<?>... params) {
        for (Method m : type.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != returnType) continue;
            if (java.util.Arrays.equals(m.getParameterTypes(), params)) return m;
        }
        return null;
    }

    private static int depth(ThreadLocal<Integer> scope) {
        Integer value = scope.get();
        return value == null ? 0 : value;
    }

    private static void enter(XC_MethodHook.MethodHookParam p, ThreadLocal<Integer> scope) {
        int previous = depth(scope);
        p.setObjectExtra("popupSourceScope", previous);
        scope.set(previous + 1);
    }

    private static void leave(XC_MethodHook.MethodHookParam p, ThreadLocal<Integer> scope) {
        Object previous = p.getObjectExtra("popupSourceScope");
        if (!(previous instanceof Integer value)) return;
        if (value == 0) scope.remove();
        else scope.set(value);
    }

    private LauncherPopupDynamicBlurHooks() {}
}
