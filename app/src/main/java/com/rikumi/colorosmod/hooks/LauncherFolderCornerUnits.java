package com.rikumi.colorosmod.hooks;

import java.lang.reflect.Method;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import static com.rikumi.colorosmod.XposedInit.log;

/** Translate a pixel radius to the launcher's G2 corner parameter, independently of density. */
final class LauncherFolderCornerUnits {
    private static Method smoothV2, instance, ratio;
    private static java.lang.reflect.Field ratioField;
    private static boolean reported;

    static void init(ClassLoader loader) {
        smoothV2 = instance = ratio = null;
        ratioField = null;
        try {
            Class<?> smooth = XposedHelpers.findClass("com.android.launcher3.util.SmoothRoundedManager", loader);
            Method version = smooth.getDeclaredMethod("useSmoothCornerV2");
            version.setAccessible(true);
            try {
                Class<?> config = XposedHelpers.findClass("com.android.launcher.theme.LauncherIconConfig", loader);
                Method singleton = config.getDeclaredMethod("getInstance");
                Method multiplier = config.getDeclaredMethod("getG2SettingCornerRatio");
                singleton.setAccessible(true);
                multiplier.setAccessible(true);
                smoothV2 = version;
                instance = singleton;
                ratio = multiplier;
                return;
            } catch (NoSuchMethodException | XposedHelpers.ClassNotFoundError obfuscated) {
                // ColorOS 17.0.2.300 R8 moves LauncherIconConfig to gr5 (singleton i(), field u).
                Class<?> obfConfig = XposedHelpers.findClassIfExists("gr5", loader);
                if (obfConfig != null) {
                    Method singleton = obfConfig.getDeclaredMethod("i");
                    java.lang.reflect.Field field = obfConfig.getDeclaredField("u");
                    if (java.lang.reflect.Modifier.isStatic(singleton.getModifiers())
                            && singleton.getReturnType() == obfConfig
                            && field.getType() == float.class) {
                        singleton.setAccessible(true);
                        field.setAccessible(true);
                        smoothV2 = version;
                        instance = singleton;
                        ratioField = field;
                    }
                }
            }
        } catch (NoSuchMethodException | NoSuchFieldException | XposedHelpers.ClassNotFoundError olderLauncher) {
            // G1 launchers accept the pixel radius directly.
        }
    }

    static float nativeRadius(float pixels) {
        return pixels * multiplier();
    }

    static float pixelRadius(float nativeRadius) {
        return nativeRadius / multiplier();
    }

    private static float multiplier() {
        if (smoothV2 == null || instance == null) return 1f;
        try {
            if (!Boolean.TRUE.equals(smoothV2.invoke(null))) return 1f;
            Object cfg = instance.invoke(null);
            if (cfg == null) return 1f;
            float multiplier = ratio != null
                    ? ((Number) ratio.invoke(cfg)).floatValue()
                    : (ratioField != null ? ratioField.getFloat(cfg) : 1f);
            if (Float.isFinite(multiplier) && multiplier > 0f) return multiplier;
        } catch (ReflectiveOperationException error) {
            if (!reported) {
                reported = true;
                log("launcher folder corner conversion failed: " + error);
            }
        }
        return 1f;
    }
}
