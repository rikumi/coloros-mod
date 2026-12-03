package com.rikumi.colorosmod.hooks;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import com.rikumi.colorosmod.xposed.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import static com.rikumi.colorosmod.XposedInit.*;

/** ColorOS 15 applies the password mix to scrim_behind through its controller. */
final class LegacyBouncerBrightnessHooks {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Set<Object> CONTROLLERS = Collections.newSetFromMap(new WeakHashMap<>());
    private static boolean restoring;
    private static final Runnable UPDATE = () -> {
        LegacyBouncerRenderHooks.refresh();
        if (LegacyBouncerRenderHooks.installed()) return;
        for (Object controller : new ArrayList<>(CONTROLLERS)) {
            if (!restoring && !isBouncer(controller)) continue;
            try { XposedHelpers.callMethod(controller, "updateBehindMixConfig"); }
            catch (Throwable error) { log("legacy bouncer brightness refresh failed: " + error); }
        }
    };

    static boolean hook(XC_LoadPackage.LoadPackageParam pkg) {
        boolean renderer = LegacyBouncerRenderHooks.hook(pkg);
        try {
            Class<?> type = XposedHelpers.findClass(
                    "com.oplus.systemui.statusbar.phone.ScrimControllerExImp", pkg.classLoader);
            XposedHelpers.findAndHookMethod(type, "getPanelPlatformMixConfig", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) return;
                    CONTROLLERS.add(p.thisObject);
                    if (renderer) return;
                    if (restoring || !readBoolCached(KEY_KEYGUARD_BOUNCER_BRIGHTNESS_ENABLED, false)
                            || !isBouncer(p.thisObject)) return;
                    try { p.setResult(adjust(p.getResult())); }
                    catch (Throwable error) { log("legacy bouncer brightness mix update failed: " + error); }
                }
            });
            XposedBridge.hookAllConstructors(type, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!p.hasThrowable()) CONTROLLERS.add(p.thisObject);
                }
            });
            // Inlined factory/getter calls otherwise bypass the registered hook.
            for (java.lang.reflect.Method method : type.getDeclaredMethods()) {
                switch (method.getName()) {
                    case "getPanelPlatformMixConfig", "updateBehindMixConfig", "refreshBehindDrawable",
                            "adjudgeScrimBehindBlurType", "scrimViewsInitted" -> XposedBridge.deoptimize(method);
                }
            }
            log("HOOK OK legacy bouncer background brightness");
            return true;
        } catch (Throwable error) {
            log("HOOK FAIL legacy bouncer brightness: " + error);
            return renderer;
        }
    }

    static Object adjust(Object config) {
        if (config == null) return null;
        Object mix = XposedHelpers.callMethod(config, "getMixColor");
        if (mix == null || XposedHelpers.getIntField(mix, "mode") != 5) return config;
        int top = XposedHelpers.getIntField(mix, "topLayerColor");
        int brightness = Math.max(0, Math.min(KEYGUARD_BOUNCER_BRIGHTNESS_MAX,
                readInt(KEY_KEYGUARD_BOUNCER_BRIGHTNESS, KEYGUARD_BOUNCER_BRIGHTNESS_DEFAULT)));
        int gray = Math.round(Color.red(top) * brightness / (float) KEYGUARD_BOUNCER_BRIGHTNESS_MAX);
        Object replacementMix = XposedHelpers.newInstance(mix.getClass(), 5,
                Color.argb(Color.alpha(top), gray, gray, gray),
                XposedHelpers.getIntField(mix, "bottomLayerColor"));
        Object replacement = XposedHelpers.newInstance(config.getClass(), replacementMix);
        XposedHelpers.callMethod(replacement, "setAlphaWithBlurAmount",
                XposedHelpers.callMethod(config, "getAlphaWithBlurAmount"));
        try {
            XposedHelpers.callMethod(replacement, "setMirrorScale", XposedHelpers.callMethod(config, "getMirrorScale"));
        } catch (NoSuchMethodError ignored) { /* Early blur configs have no mirror scale property. */ }
        return replacement;
    }

    private static boolean isBouncer(Object extension) {
        try { if (XposedHelpers.getBooleanField(extension, "isEnteringBouncer")) return true; }
        catch (Throwable ignored) { }
        try {
            Object controller = XposedHelpers.callMethod(extension, "getScrimController");
            Object state = XposedHelpers.callMethod(controller, "getState");
            return state instanceof Enum<?> value && (value.name().equals("BOUNCER")
                    || value.name().equals("BOUNCER_SCRIMMED"));
        } catch (Throwable ignored) { return false; }
    }

    static void refresh() { MAIN.removeCallbacks(UPDATE); MAIN.post(UPDATE); }
    static void cleanup() {
        MAIN.removeCallbacks(UPDATE);
        restoring = true;
        LegacyBouncerRenderHooks.cleanup();
        UPDATE.run();
        CONTROLLERS.clear();
    }
}
