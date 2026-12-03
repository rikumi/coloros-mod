package com.rikumi.colorosmod.hooks;

import android.os.Build;
import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import static com.rikumi.colorosmod.XposedInit.*;

/** Use the launcher's native NONE direction for app transitions. */
final class LandscapeAppRotationHooks {
    private static final String ROTATION_UTIL = "com.oplus.animation.core.util.RotationAnimUtil";

    static void hook(XC_LoadPackage.LoadPackageParam lp) {
        if (Build.VERSION.SDK_INT < 37 || !"com.android.launcher".equals(lp.processName)) return;
        try {
            Class<?> direction = XposedHelpers.findClass(
                    ROTATION_UTIL + "$RotationDirection", lp.classLoader);
            Object none = null;
            Object[] constants = direction.getEnumConstants();
            if (constants != null) {
                for (Object value : constants) {
                    if (value instanceof Enum<?> item && "NONE".equals(item.name())) none = value;
                }
            }
            if (none == null) throw new IllegalStateException("RotationDirection.NONE missing");

            Method target = findDirectionMethod(lp.classLoader, direction);
            final Object noRotation = none;
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (p.args[0] != null && readBool(KEY_DISABLE_LANDSCAPE_APP_ROTATION, false)) {
                        // Keep the native launch/close animation, surface transforms,
                        // finish callbacks and screen-orientation handling intact.
                        p.setResult(noRotation);
                    }
                }
            });
            log("HOOK OK launcher app rotation direction: " + target);
        } catch (Throwable error) { log("landscape app rotation hook unavailable: " + error); }
    }

    private static Method findDirectionMethod(ClassLoader loader, Class<?> direction)
            throws ReflectiveOperationException {
        Class<?> utility = XposedHelpers.findClassIfExists(ROTATION_UTIL, loader);
        if (utility == null) {
            // Launcher 17.5.5 merges the utility into p16 and moves the params to ah9.
            // App launch, close, and swipe-home still call this native RUS-gated resolver.
            Class<?> mergedUtility = Class.forName("p16", false, loader);
            Class<?> params = Class.forName("ah9", false, loader);
            Method method = mergedUtility.getDeclaredMethod("w", params);
            if (Modifier.isStatic(method.getModifiers()) && method.getReturnType() == direction) {
                return method;
            }
            throw new NoSuchMethodException("p16#w(ah9) rotation direction");
        }

        // Launcher 17.3.12 keeps the params nested. The direction reversal method
        // takes the enum itself and is used during predictive-back cancellation.
        Method target = null;
        for (Method method : utility.getDeclaredMethods()) {
            Class<?>[] args = method.getParameterTypes();
            if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != direction
                    || args.length != 1 || args[0] == direction
                    || !args[0].getName().startsWith(ROTATION_UTIL + "$")) continue;
            if (target != null) throw new IllegalStateException("Ambiguous rotation direction method");
            target = method;
        }
        if (target == null) throw new NoSuchMethodException("getAppRotationDirection");
        return target;
    }

    private LandscapeAppRotationHooks() {}
}
