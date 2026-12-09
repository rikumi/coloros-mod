package com.rikumi.colorosmod.hooks;

import android.graphics.Color;
import android.view.View;
import com.rikumi.colorosmod.xposed.*;
import java.util.*;
import static com.rikumi.colorosmod.XposedInit.*;

/** Adjust the configuration consumed by each ColorOS 15 scrim renderer, then restore it. */
final class LegacyBouncerRenderHooks {
    private static final Set<Object> CONTROLLERS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<Object> PROXIES = Collections.newSetFromMap(new WeakHashMap<>());
    private static final ThreadLocal<Boolean> APPLYING = ThreadLocal.withInitial(() -> false);
    private static boolean installed, restoring, reported;

    static boolean hook(XC_LoadPackage.LoadPackageParam pkg) {
        try {
            Class<?> controller = XposedHelpers.findClass(
                    "com.android.systemui.statusbar.phone.ScrimController", pkg.classLoader);
            XC_MethodHook track = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) { CONTROLLERS.add(p.thisObject); }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    CONTROLLERS.add(p.thisObject);
                    if (!p.hasThrowable() && p.method != null && p.method.getName().equals("transitionTo")) refresh();
                }
            };
            XposedBridge.hookAllConstructors(controller, track);
            for (String name : new String[] { "attachViews", "transitionTo", "applyState", "updateScrims" })
                XposedBridge.hookAllMethods(controller, name, track);
            Class<?> proxy = XposedHelpers.findClass(
                    "com.oplusos.systemui.common.blurability.ViewBlurProxy", pkg.classLoader);
            for (String name : new String[] { "applyConfigToPlatformBlur", "applyConfigToMotionBlur", "applyConfigToStaticBlur" }) {
                installed |= !XposedBridge.hookAllMethods(proxy, name, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        if (APPLYING.get() || !passwordProxy(p.thisObject)) return;
                        PROXIES.add(p.thisObject);
                        if (restoring || !readBoolCached(KEY_KEYGUARD_BOUNCER_BRIGHTNESS_ENABLED, false)) return;
                        List<Object[]> saved = new ArrayList<>();
                        p.setObjectExtra("bouncer_render_config", saved);
                        APPLYING.set(true);
                        try {
                            boolean platform = name.equals("applyConfigToPlatformBlur");
                            boolean motion = name.equals("applyConfigToMotionBlur");
                            Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
                            for (String getter : platform
                                    ? new String[] { "getBlurConfig", "getStackBlurConfigFirst", "getStackBlurConfigSecond" }
                                    : new String[] { "getBlurConfig" }) {
                                Object config;
                                try { config = XposedHelpers.callMethod(p.thisObject, getter); }
                                catch (NoSuchMethodError absent) { continue; }
                                if (config == null || !seen.add(config)) continue;
                                String mixGetter = platform ? "getPlatformMixConfig" : motion ? "getMotionBlurMixConfig" : null;
                                String mixSetter = platform ? "setPlatformMixConfig" : motion ? "setMotionBlurMixConfig" : null;
                                int color = (Integer) XposedHelpers.callMethod(config, "getBlurColor");
                                Object mix = mixGetter == null ? null : XposedHelpers.callMethod(config, mixGetter);
                                saved.add(new Object[] { config, color, mix, mixSetter });
                                Object source = mix;
                                Object nativeSingle = platform ? null : platformSingle(config);
                                // Some legacy scrims only populate the platform material.
                                // Motion blur ignores it unless the motion slot is populated.
                                if (motion && source == null) source = nativeSingle;
                                int mask = color;
                                if (!platform && Color.alpha(mask) == 0 && nativeSingle != null) {
                                    Object material = XposedHelpers.callMethod(nativeSingle, "getMixColor");
                                    mask = XposedHelpers.getIntField(material, "topLayerColor");
                                }
                                XposedHelpers.callMethod(config, "setBlurColor", adjustColor(mask));
                                if (mixSetter != null) XposedHelpers.callMethod(config, mixSetter,
                                        LegacyBouncerBrightnessHooks.adjust(source));
                            }
                        } catch (Throwable error) {
                            restore(saved);
                            saved.clear();
                            report(error);
                        }
                    }
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        Object saved = p.getObjectExtra("bouncer_render_config");
                        if (!(saved instanceof List<?> states)) return;
                        try { restore(states); } finally { APPLYING.set(false); }
                    }
                }).isEmpty();
            }
            for (java.lang.reflect.Method method : proxy.getDeclaredMethods())
                if (Set.of("applyBlurConfig", "setBlurType", "setBlurAmount", "setBlurEnabled").contains(method.getName()))
                    XposedBridge.deoptimize(method);
        } catch (Throwable error) { report(error); }
        return installed;
    }

    private static Object platformSingle(Object config) {
        Object platform = XposedHelpers.callMethod(config, "getPlatformMixConfig");
        if (platform == null) return null;
        try {
            Object mix = XposedHelpers.callMethod(platform, "getMixColor");
            return mix != null && XposedHelpers.getIntField(mix, "mode") == 5 ? platform : null;
        } catch (NoSuchMethodError absent) { return null; }
    }

    private static int adjustColor(int color) {
        int value = Math.max(0, Math.min(KEYGUARD_BOUNCER_BRIGHTNESS_MAX,
                readInt(KEY_KEYGUARD_BOUNCER_BRIGHTNESS, KEYGUARD_BOUNCER_BRIGHTNESS_DEFAULT)));
        float scale = value / (float) KEYGUARD_BOUNCER_BRIGHTNESS_MAX;
        return Color.argb(Color.alpha(color), Math.round(Color.red(color) * scale),
                Math.round(Color.green(color) * scale), Math.round(Color.blue(color) * scale));
    }

    private static void restore(List<?> states) {
        for (int i = states.size() - 1; i >= 0; i--) {
            Object[] state = (Object[]) states.get(i);
            try {
                XposedHelpers.callMethod(state[0], "setBlurColor", state[1]);
                if (state[3] != null) XposedHelpers.callMethod(state[0], (String) state[3], state[2]);
            } catch (Throwable error) { report(error); }
        }
    }

    private static Object property(Object object, String getter, String field) {
        try { return XposedHelpers.callMethod(object, getter); }
        catch (NoSuchMethodError absent) { return XposedHelpers.getObjectField(object, field); }
    }

    private static boolean passwordProxy(Object proxy) {
        try {
            Object view = XposedHelpers.callMethod(proxy, "getView");
            for (Object controller : new ArrayList<>(CONTROLLERS)) {
                Object state = property(controller, "getState", "mState");
                if (!(state instanceof Enum<?> value) || !(value.name().equals("BOUNCER")
                        || value.name().equals("BOUNCER_SCRIMMED"))) continue;
                if (view == property(controller, "getScrimBehind", "mScrimBehind")
                        || view == property(controller, "getScrimInFront", "mScrimInFront")) return true;
            }
        } catch (Throwable error) { report(error); }
        return false;
    }

    static boolean installed() { return installed; }
    static void refresh() {
        for (Object proxy : new ArrayList<>(PROXIES)) {
            try {
                XposedHelpers.callMethod(proxy, "applyBlurConfig");
                Object view = XposedHelpers.callMethod(proxy, "getView");
                if (view instanceof View host) host.invalidate();
            } catch (Throwable error) { report(error); }
        }
    }
    static void cleanup() {
        restoring = true;
        refresh();
        PROXIES.clear(); CONTROLLERS.clear();
    }
    private static void report(Throwable error) {
        if (!reported) { reported = true; log("legacy bouncer render adjustment failed: " + error); }
    }
}
