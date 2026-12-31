package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.graphics.RuntimeShader;
import com.rikumi.colorosmod.TileBackgroundEnhancement;
import com.rikumi.colorosmod.xposed.*;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/** Manage clean frosted-glass + saturation filter shader effects on ColorOS 17 QS tiles. */
final class TileBackgroundSaturationHooks {
    private static Class<?> effectInterface;
    private static final WeakHashMap<Object, Boolean> trackedDrawables = new WeakHashMap<>();
    private static final WeakHashMap<Object, Boolean> trackedShaders = new WeakHashMap<>();
    private static boolean failed;
    private static int lastDiagnostic = Integer.MIN_VALUE;

    static void hook(ClassLoader loader) {
        failed = false;
        lastDiagnostic = Integer.MIN_VALUE;
        try {
            effectInterface = XposedHelpers.findClass(
                    "com.oplus.posteffect.agsl.effects.IShaderEffect", loader);
            Class<?> shaderClass = XposedHelpers.findClass(
                    "com.oplus.posteffect.agsl.DrawableShader", loader);
            // DrawableShader.copyAllEffectsFrom only copies keys already present in target.effects.
            // Sync our custom effect key beforehand so native rebuild & pushUniforms handle it.
            XposedHelpers.findAndHookMethod(shaderClass, "copyAllEffectsFrom", shaderClass,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (failed || effectInterface == null || p.args[0] == null) return;
                            try {
                                Map<String, Object> src = effects(p.args[0]);
                                Map<String, Object> dst = effects(p.thisObject);
                                Object srcEffect = src.get(TileBackgroundEnhancement.EFFECT);
                                if (TileBackgroundEnhancement.isOwnEffect(srcEffect)) {
                                    if (!TileBackgroundEnhancement.isOwnEffect(
                                            dst.get(TileBackgroundEnhancement.EFFECT))) {
                                        dst.put(TileBackgroundEnhancement.EFFECT,
                                                TileBackgroundEnhancement.copyEffect(
                                                        effectInterface, srcEffect));
                                    }
                                    synchronized (trackedShaders) {
                                        trackedShaders.put(p.thisObject, true);
                                    }
                                } else if (dst.remove(TileBackgroundEnhancement.EFFECT) != null) {
                                    synchronized (trackedShaders) {
                                        trackedShaders.remove(p.thisObject);
                                    }
                                }
                            } catch (Throwable error) {
                                log("tile saturation copyAllEffectsFrom sync failed: " + error);
                            }
                        }
                    });
        } catch (Throwable error) {
            failed = true;
            log("tile background saturation effect unavailable: " + error);
        }
    }

    static boolean isAvailable() {
        return !failed && effectInterface != null;
    }

    static boolean isEnabled() {
        return isAvailable() && readBoolCached(TileBackgroundEnhancement.ENABLED, false);
    }

    static boolean hasTrackedEffects() {
        synchronized (trackedDrawables) {
            if (!trackedDrawables.isEmpty()) return true;
        }
        synchronized (trackedShaders) {
            return !trackedShaders.isEmpty();
        }
    }

    static int currentPercent() {
        return TileBackgroundEnhancement.clamp(
                readIntCached(TileBackgroundEnhancement.VALUE, TileBackgroundEnhancement.DEFAULT));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> effects(Object shader) {
        return (Map<String, Object>) XposedHelpers.getObjectField(shader, "effects");
    }

    /**
     * Apply clean glass affine + saturation filter to a QS tile BlurDrawable.
     *
     * @param drawable   com.oplus.posteffect.drawable.BlendDrawable / BlurDrawable
     * @param scale      affine scale A for panel underlay
     * @param bias       affine bias B for neutral glass lift
     * @param active     true to run glass+saturation replacement; false for passthrough (active/excluded tile)
     * @param restoring  true during cleanup/hot-reload restoration
     */
    static void applyGlass(Object drawable, float scale, float bias,
            boolean active, boolean restoring) {
        if (failed || effectInterface == null || drawable == null) return;
        try {
            boolean featureEnabled = !restoring && readBoolCached(TileBackgroundEnhancement.ENABLED, false);
            int percent = currentPercent();
            boolean removeEffect = !featureEnabled;
            boolean effectiveActive = featureEnabled && active;

            Object lock = XposedHelpers.callMethod(drawable, "getDataLock");
            boolean needsInvalidate;
            synchronized (lock) {
                Object shader = XposedHelpers.callMethod(drawable, "getDrawableShader");
                if (shader == null) return;
                synchronized (trackedDrawables) {
                    if (removeEffect) {
                        trackedDrawables.remove(drawable);
                    } else {
                        trackedDrawables.put(drawable, true);
                    }
                }
                needsInvalidate = updateShaderLocked(
                        shader, scale, bias, effectiveActive, percent, removeEffect);
                if (needsInvalidate) {
                    XposedHelpers.setBooleanField(drawable, "contentDirty", true);
                }
            }
            if (needsInvalidate) {
                XposedHelpers.callMethod(drawable, "invalidate");
            }
        } catch (Throwable error) {
            failed = true;
            log("tile background saturation failed, reverting to native shader: " + error);
            cleanup();
        }
    }

    /** Convenience helper for passthrough / removal when a tile is excluded or feature disabled. */
    static void applyPassthrough(Object drawable, boolean restoring) {
        applyGlass(drawable, 1.0f, 0.0f, false, restoring);
    }

    static boolean needsSync(Object drawable, boolean adjustable, boolean restoring) {
        if (failed || effectInterface == null || drawable == null) return false;
        boolean featureEnabled = !restoring && readBoolCached(TileBackgroundEnhancement.ENABLED, false);
        try {
            Object shader = XposedHelpers.callMethod(drawable, "getDrawableShader");
            if (shader == null) return false;
            Object existing = effects(shader).get(TileBackgroundEnhancement.EFFECT);
            if (!featureEnabled) return existing != null;
            if (!adjustable) {
                return TileBackgroundEnhancement.isOwnEffect(existing)
                        && !TileBackgroundEnhancement.matches(existing, 1.0f, 0.0f, false, currentPercent());
            }
            if (!TileBackgroundEnhancement.isOwnEffect(existing)) return true;
            // Check percent mismatch; affine A/B updates flow through applyBlurConfig/setShaderBlendParams.
            Object stateKey = XposedHelpers.callMethod(existing, "getUniformStateKey");
            return stateKey == null || !stateKey.toString().startsWith("1:" + currentPercent() + ":");
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void clearIfDisabled(boolean restoring) {
        if (effectInterface == null) return;
        if (!restoring && readBoolCached(TileBackgroundEnhancement.ENABLED, false)) return;
        removeAllTracked();
    }

    private static boolean updateShaderLocked(Object shader, float scale, float bias,
            boolean active, int percent, boolean removeEffect) {
        Map<String, Object> effects = effects(shader);
        Object existing = effects.get(TileBackgroundEnhancement.EFFECT);
        if (removeEffect) {
            boolean removed = effects.remove(TileBackgroundEnhancement.EFFECT) != null;
            synchronized (trackedShaders) {
                trackedShaders.remove(shader);
            }
            if (removed) {
                XposedHelpers.callMethod(shader, "updateShaderBlendParams", true);
                if (lastDiagnostic != Integer.MIN_VALUE) {
                    lastDiagnostic = Integer.MIN_VALUE;
                    android.util.Log.i("ColorOSMod-Material",
                            "tile saturation filter restored to native shader");
                }
            }
            return removed;
        }
        // When a tile temporarily enters an excluded/active state, avoid installing a new
        // effect if it wasn't installed yet; if already installed, switch to passthrough (z=0)
        // to avoid RuntimeShader recompilation jitter during state animations.
        if (!active && !TileBackgroundEnhancement.isOwnEffect(existing)) {
            return false;
        }
        synchronized (trackedShaders) {
            trackedShaders.put(shader, true);
        }
        boolean changed;
        if (!TileBackgroundEnhancement.isOwnEffect(existing)) {
            existing = TileBackgroundEnhancement.createEffect(
                    effectInterface, scale, bias, active, percent);
            effects.put(TileBackgroundEnhancement.EFFECT, existing);
            XposedHelpers.callMethod(shader, "updateShaderBlendParams", true);
            changed = true;
        } else if (!TileBackgroundEnhancement.matches(existing, scale, bias, active, percent)) {
            TileBackgroundEnhancement.updateEffect(existing, scale, bias, active, percent);
            changed = true;
        } else {
            changed = false;
        }
        RuntimeShader runtime = (RuntimeShader) XposedHelpers.callMethod(shader, "getShaderDirect");
        if (runtime == null) {
            throw new IllegalStateException("Background RuntimeShader is unavailable");
        }
        XposedHelpers.callMethod(existing, "pushUniforms", runtime);
        if (active && lastDiagnostic != percent) {
            lastDiagnostic = percent;
            android.util.Log.i("ColorOSMod-Material",
                    "tile clean-glass saturation filter applied: percent=" + percent
                            + "%, gain=" + TileBackgroundEnhancement.saturationGain(percent)
                            + ", A=" + scale + ", B=" + bias);
        }
        return changed;
    }

    private static void removeAllTracked() {
        ArrayList<Object> drawables;
        synchronized (trackedDrawables) {
            drawables = new ArrayList<>(trackedDrawables.keySet());
            trackedDrawables.clear();
        }
        for (Object drawable : drawables) {
            if (drawable == null) continue;
            try {
                Object lock = XposedHelpers.callMethod(drawable, "getDataLock");
                boolean removed;
                synchronized (lock) {
                    Object shader = XposedHelpers.callMethod(drawable, "getDrawableShader");
                    removed = shader != null && updateShaderLocked(shader, 1.0f, 0.0f, false, 0, true);
                    if (removed) {
                        XposedHelpers.setBooleanField(drawable, "contentDirty", true);
                    }
                }
                if (removed) {
                    XposedHelpers.callMethod(drawable, "invalidate");
                }
            } catch (Throwable error) {
                log("tile saturation drawable cleanup failed: " + error);
            }
        }
        ArrayList<Object> leftoverShaders;
        synchronized (trackedShaders) {
            leftoverShaders = new ArrayList<>(trackedShaders.keySet());
            trackedShaders.clear();
        }
        for (Object shader : leftoverShaders) {
            if (shader == null) continue;
            try {
                updateShaderLocked(shader, 1.0f, 0.0f, false, 0, true);
            } catch (Throwable error) {
                log("tile saturation shader cleanup failed: " + error);
            }
        }
    }

    static void cleanup() {
        removeAllTracked();
        lastDiagnostic = Integer.MIN_VALUE;
    }

    private TileBackgroundSaturationHooks() {}
}
