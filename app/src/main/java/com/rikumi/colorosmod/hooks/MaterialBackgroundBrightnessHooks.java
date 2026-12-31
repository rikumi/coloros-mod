package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import com.rikumi.colorosmod.TileBackgroundEnhancement;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import com.rikumi.colorosmod.xposed.*;

/** ColorOS 17 card tint brightness, preserving native coverage and active tiles. */
final class MaterialBackgroundBrightnessHooks {
    private static final int NOTIFICATION = 1, TILE = 2;
    private static final ReferenceQueue<Object> queue = new ReferenceQueue<>();
    // BlurMixConfig has structural equality and a mutable hashCode. Use weak identity keys.
    private static final Map<Key, Integer> configs = new HashMap<>();
    private static final Map<Key, WeakReference<Object>> shaderSources = new HashMap<>();
    private static final WeakHashMap<Object, Boolean> tileProxies = new WeakHashMap<>();
    private static final WeakHashMap<Object, Boolean> tileDrawableState = new WeakHashMap<>();
    private static final WeakHashMap<Object, float[]> tileDrawableAffine = new WeakHashMap<>();
    private static final WeakHashMap<Object, Boolean> activeSliderProxies = new WeakHashMap<>();
    private static final WeakHashMap<Object, Integer> nativeTileBlurRadius = new WeakHashMap<>();
    private static final int DEFAULT_NATIVE_TILE_BLUR_RADIUS = 250;
    private static final ThreadLocal<Boolean> applyingParams = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final WeakHashMap<Object, Boolean> notificationProxies = new WeakHashMap<>();
    private static final WeakHashMap<Drawable, Boolean> solidTiles = new WeakHashMap<>();
    private static final WeakHashMap<Object, WeakReference<Object>> notificationConfigs = new WeakHashMap<>();
    private static Class<?> shaderParam, shaderMix, groupOverlay, qsSeekBar, platformRenderer, notificationRow;
    private static Class<?> tileViewTags;
    private static int activeTileAttr, inoperableTileAttr;
    private static final WeakHashMap<Object, WeakReference<View>> groupHeaderRenderers = new WeakHashMap<>();

    private static boolean restoring;
    private static String lastSettings;
    private static int lastNotificationDiagnostic = Integer.MIN_VALUE, lastTileDiagnostic = Integer.MIN_VALUE;
    private static int lastOpacityDiagnostic = Integer.MIN_VALUE;
    private static int lastTileOpacityDiagnostic = Integer.MIN_VALUE;
    private static final class Key extends WeakReference<Object> {
        private final int hash;
        Key(Object value) { super(value, queue); hash = System.identityHashCode(value); }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return this == other || (other instanceof Key key && get() != null && get() == key.get());
        }
    }
    private static synchronized void mark(Object config, int kind) {
        // The ROM strips InnerClasses metadata: getSimpleName() may include the
        // enclosing binary name (BlurMixConfig$BlurMixMultiWithShader).
        if (config == null || shaderMix == null || !shaderMix.isInstance(config)) return;
        for (Object old; (old = queue.poll()) != null;) {
            configs.remove(old);
            shaderSources.remove(old);
        }
        if (configs.put(new Key(config), kind) == null)
            shaderSources.put(new Key(XposedHelpers.callMethod(config, "getMixMultiShaderParams")), new WeakReference<>(config));
    }
    private static synchronized Integer kind(Object config) { return configs.get(new Key(config)); }
    static void markNotification(Object config) { mark(config, NOTIFICATION); }

    static void hook(XC_LoadPackage.LoadPackageParam lp) {
        try {
            shaderParam = XposedHelpers.findClass("com.oplus.posteffect.agsl.ShaderBlendParam", lp.classLoader);
            shaderMix = XposedHelpers.findClass("com.oplusos.systemui.common.blurability.BlurMixConfig$BlurMixMultiWithShader", lp.classLoader);
            restoring = false;
            notificationRow = XposedHelpers.findClass("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow", lp.classLoader);
            groupOverlay = XposedHelpers.findClass("com.oplus.systemui.statusbar.notification.view.GroupOverlayContainerView", lp.classLoader);
            qsSeekBar = XposedHelpers.findClass("com.oplus.systemui.qs.base.seek.OplusQsVerticalSeekBar", lp.classLoader);
            tileViewTags = XposedHelpers.findClass("com.oplus.systemui.qs.base.res.util.ViewTagUtils", lp.classLoader);
            Class<?> flags = XposedHelpers.findClass("com.oplus.systemui.qs.base.res.model.TileViewFlag", lp.classLoader);
            activeTileAttr = (Integer) XposedHelpers.callMethod(XposedHelpers.getStaticObjectField(flags, "Active"), "getAttr");
            inoperableTileAttr = (Integer) XposedHelpers.callMethod(XposedHelpers.getStaticObjectField(flags, "Inoperable"), "getAttr");
            Class<?> renderer = XposedHelpers.findClass(
                    "com.oplusos.systemui.common.blurability.platformblur.PlatformBlurDrawable", lp.classLoader);
            platformRenderer = renderer;
            TileBackgroundSaturationHooks.hook(lp.classLoader);
            deoptimizeMethods(renderer, "applyBlurConfig", "changeBlurColor");
            Class<?> proxyClass = XposedHelpers.findClassIfExists(
                    "com.oplusos.systemui.common.blurability.ViewBlurProxy", lp.classLoader);
            if (proxyClass != null) {
                deoptimizeMethods(proxyClass, "applyConfigToPlatformBlur", "applyBlurConfig");
            }
            Class<?> blend = XposedHelpers.findClass("com.oplus.posteffect.drawable.BlendDrawable", lp.classLoader);
            XposedHelpers.findAndHookMethod(blend, "setShaderBlendParams", ArrayList.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (Boolean.TRUE.equals(applyingParams.get())) return;
                    Boolean adjustable = resolveTileSaturationState(p.thisObject, p.args[0]);
                    if (Boolean.TRUE.equals(adjustable) && !restoring && TileBackgroundSaturationHooks.isEnabled()
                            && p.args[0] instanceof List<?> rawList && rawList.size() >= 4) {
                        @SuppressWarnings("unchecked")
                        List<Object> nativeParams = (List<Object>) rawList;
                        float[] affine = new float[2];
                        ArrayList<Object> replaced = buildTileParams(nativeParams, affine);
                        if (replaced != null && affine[0] >= 0f) {
                            p.setObjectExtra("cm_tile_affine", affine);
                            p.setObjectExtra("cm_tile_fallback", nativeParams);
                            p.args[0] = replaced;
                        }
                    }
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || Boolean.TRUE.equals(applyingParams.get())) return;
                    Object extra = p.getObjectExtra("cm_tile_affine");
                    if (extra instanceof float[] affine) {
                        TileBackgroundSaturationHooks.applyGlass(p.thisObject, affine[0], affine[1], true, restoring);
                        if (!TileBackgroundSaturationHooks.isAvailable()) {
                            Object fallback = p.getObjectExtra("cm_tile_fallback");
                            if (fallback != null) submitShaderParams(p.thisObject, fallback);
                        } else {
                            synchronized (tileDrawableAffine) { tileDrawableAffine.put(p.thisObject, affine); }
                        }
                        return;
                    }
                    Boolean adjustable = resolveTileSaturationState(p.thisObject, p.args[0]);
                    if (adjustable != null) {
                        TileBackgroundSaturationHooks.applyPassthrough(p.thisObject, restoring);
                    }
                }
            });
            // Modify the actual renderer output. The helper may have been inlined;
            // tagging its input and hooking the helper does not guarantee execution.
            XposedBridge.hookAllMethods(renderer, "applyBlurConfig", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || p.getResult() == null) return;
                    applyToRenderer(p.thisObject, XposedHelpers.callMethod(p.args[0], "getPlatformMixConfig"), (Float) p.args[1]);
                }
            });
            XposedBridge.hookAllMethods(renderer, "changeBlurColor", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!p.hasThrowable()) applyToRenderer(p.thisObject, p.args[0], 1f);
                }
            });
            XposedHelpers.findAndHookMethod(
                    "com.oplus.systemui.statusbar.notification.row.NotificationBackgroundViewExtImp", lp.classLoader,
                    "draw", Canvas.class, android.graphics.drawable.Drawable.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Object proxy = XposedHelpers.callMethod(p.thisObject, "getViewBlurProxy");
                    if (proxy == null) return;
                    refreshNotificationProxy(proxy);
                }
            });
            Class<?> tiles = XposedHelpers.findClass(
                    "com.oplus.systemui.qs.base.res.drawable.MixColorTileDrawable", lp.classLoader);
            XposedBridge.hookAllMethods(tiles, "updatePlatformMixConfig", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    markTileConfig(p.args[0], p.args[1]);
                    syncTileBlurRadius(p.args[0]);
                    tileProxies.put(p.args[0], true);
                }
            });
            // Also discover already visible tiles after hot reload and track initial configs.
            XposedHelpers.findAndHookMethod(tiles, "draw", Canvas.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Object drawable = XposedHelpers.getObjectField(p.thisObject, "autoBlurDrawable");
                    Object proxy = XposedHelpers.callMethod(drawable, "getViewBlurProxy");
                    boolean needRadius = hasTileBlurRadiusWork();
                    boolean needSaturation = TileBackgroundSaturationHooks.isEnabled()
                            || TileBackgroundSaturationHooks.hasTrackedEffects();
                    if (!restoring && !tileColorAdjustEnabled() && !needRadius && !needSaturation) {
                        if (!tileProxies.containsKey(proxy)) tileProxies.put(proxy, true);
                        return;
                    }
                    Object config = XposedHelpers.callMethod(proxy, "getBlurConfig");
                    Object mix = XposedHelpers.callMethod(config, "getPlatformMixConfig");
                    Integer before = kind(mix);
                    Object blurDrawable = resolveProxyBlurDrawable(proxy);
                    markTileConfig(proxy, mix, blurDrawable);
                    boolean radiusChanged = needRadius && syncTileBlurRadiusConfig(config);
                    Integer after = kind(mix);
                    if (tileProxies.put(proxy, true) == null || radiusChanged || !java.util.Objects.equals(before, after))
                        XposedHelpers.callMethod(proxy, "applyBlurConfig");
                    if (needSaturation) {
                        syncProxyTileSaturation(proxy, blurDrawable, Integer.valueOf(TILE).equals(after));
                    }
                }
            });
            // Highlight Wi-Fi/Bluetooth cards can use a solid GradientTileDrawable,
            // bypassing the blur renderer entirely. Reuse its native path/filter.
            XposedHelpers.findAndHookMethod("com.oplus.systemui.qs.base.res.drawable.GradientTileDrawable",
                    lp.classLoader, "draw", Canvas.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Drawable tile = (Drawable) p.thisObject;
                    if (drawSolidTile(tile, (Canvas) p.args[0])) p.setResult(null);
                }
            });
            // Merged notification surfaces and both layers of the QS vertical
            // sliders use AutoBlurDrawable directly, bypassing MixColorTileDrawable.
            XposedHelpers.findAndHookMethod(
                    "com.oplusos.systemui.common.blurability.drawable.AutoBlurDrawable", lp.classLoader,
                    "draw", Canvas.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Object proxy = XposedHelpers.callMethod(p.thisObject, "getViewBlurProxy");
                    Object view = XposedHelpers.callMethod(proxy, "getView");
                    int kind;
                    WeakHashMap<Object, Boolean> tracked;
                    if (qsSeekBar.isInstance(view)) {
                        boolean needRadius = hasTileBlurRadiusWork();
                        boolean needSaturation = TileBackgroundSaturationHooks.isEnabled()
                                || TileBackgroundSaturationHooks.hasTrackedEffects();
                        if (isActiveSeekBarProxy(proxy, view)) {
                            if (!restoring && !needRadius && !needSaturation
                                    && !tileProxies.containsKey(proxy)
                                    && activeSliderProxies.containsKey(proxy)) {
                                return;
                            }
                            Object config = XposedHelpers.callMethod(proxy, "getBlurConfig");
                            Object mix = XposedHelpers.callMethod(config, "getPlatformMixConfig");
                            boolean wasAdjusted = tileProxies.remove(proxy) != null;
                            synchronized (MaterialBackgroundBrightnessHooks.class) {
                                wasAdjusted |= configs.remove(new Key(mix)) != null;
                            }
                            Object blurDrawable = resolveProxyBlurDrawable(proxy);
                            recordTileDrawableState(blurDrawable, false);
                            if (needSaturation) {
                                syncProxyTileSaturation(proxy, blurDrawable, false);
                            }
                            boolean radiusChanged = needRadius && syncTileBlurRadiusConfig(config);
                            if (wasAdjusted || radiusChanged) XposedHelpers.callMethod(proxy, "applyBlurConfig");
                            if (activeSliderProxies.put(proxy, true) == null) diagnostic("active slider foreground preserved");
                            return;
                        }
                        if (!restoring && !tileColorAdjustEnabled() && !needRadius && !needSaturation) {
                            if (!tileProxies.containsKey(proxy)) tileProxies.put(proxy, true);
                            return;
                        }
                        kind = TILE; tracked = tileProxies;
                    }
                    else if (groupOverlay.isInstance(view)) { kind = NOTIFICATION; tracked = notificationProxies; }
                    else return;
                    Object config = XposedHelpers.callMethod(proxy, "getBlurConfig");
                    Object mix = XposedHelpers.callMethod(config, "getPlatformMixConfig");
                    boolean needRadius = kind == TILE && hasTileBlurRadiusWork();
                    boolean radiusChanged = needRadius && syncTileBlurRadiusConfig(config);
                    boolean needsApply = tracked.put(proxy, true) == null || kind(mix) == null || radiusChanged;
                    Object blurDrawable = kind == TILE ? resolveProxyBlurDrawable(proxy) : null;
                    if (kind == TILE) markTileConfig(proxy, mix, blurDrawable);
                    else markProxy(proxy, kind);
                    Integer resolvedKind = kind(mix);
                    if (needsApply && (resolvedKind != null || radiusChanged)) {
                        diagnostic("background discovered: kind=" + kind + ", view=" + view.getClass().getName());
                        XposedHelpers.callMethod(proxy, "applyBlurConfig");
                    }
                    if (kind == TILE && (TileBackgroundSaturationHooks.isEnabled()
                            || TileBackgroundSaturationHooks.hasTrackedEffects())) {
                        syncProxyTileSaturation(proxy, blurDrawable, Integer.valueOf(TILE).equals(resolvedKind));
                    }
                }
            });
            // Collapsed group headers wrap a PlatformBlurDrawable owned by an
            // unattached helper View, so neither row-background hook can discover it.
            XposedHelpers.findAndHookMethod(
                    "com.oplus.systemui.statusbar.notification.stack.NotificationChildrenContainerExtImp$NotificationHeaderMaskColorDrawable",
                    lp.classLoader, "draw", Canvas.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Object drawable = XposedHelpers.getObjectField(p.thisObject, "drawable");
                    if (!platformRenderer.isInstance(drawable) || groupHeaderRenderers.containsKey(drawable)) return;
                    Object mask = XposedHelpers.getObjectField(p.thisObject, "maskColor");
                    if (!NotificationLayoutCompat.hasField(mask.getClass(), "f$0")) return;
                    Object extension = XposedHelpers.getObjectField(mask, "f$0");
                    Object container = XposedHelpers.callMethod(extension, "getNotificationChildrenContainer");
                    Object row = XposedHelpers.callMethod(container, "getContainingNotification");
                    if (!(row instanceof View owner)) return;
                    groupHeaderRenderers.put(drawable, new WeakReference<>(owner));
                    refreshGroupHeader(drawable, owner);
                    diagnostic("group header background discovered");
                }
            });
            diagnostic("renderer hooks installed");
        } catch (Throwable error) { log("material background brightness hook failed: " + error); }
    }

    @SuppressWarnings("unchecked")
    private static void applyToRenderer(Object renderer, Object config, float blurAmount) {
        Integer kind = kind(config);
        Object drawable = XposedHelpers.getObjectField(renderer, "blurDrawable");
        if (restoring) {
            if (isTrackedTileDrawable(drawable, kind)) {
                TileBackgroundSaturationHooks.applyPassthrough(drawable, true);
            }
            return;
        }
        if (kind == null) {
            Boolean state = getTileDrawableState(drawable);
            if (Boolean.FALSE.equals(state)) {
                TileBackgroundSaturationHooks.applyPassthrough(drawable, false);
                return;
            }
            if (Boolean.TRUE.equals(state) && shaderMix != null && shaderMix.isInstance(config)) {
                kind = TILE;
            } else {
                return;
            }
        }
        if (kind == TILE) {
            synchronized (tileDrawableState) { tileDrawableState.put(drawable, Boolean.TRUE); }
        } else if (kind == NOTIFICATION) {
            synchronized (tileDrawableState) { tileDrawableState.remove(drawable); }
            synchronized (tileDrawableAffine) { tileDrawableAffine.remove(drawable); }
        }
        if (kind == NOTIFICATION) {
            if (!NotificationBackgroundBrightnessHooks.materialEnabled()) return;
            int brightness = readBoolCached(NotificationBackgroundBrightnessHooks.ENABLED, false)
                    ? NotificationBackgroundBrightnessHooks.brightnessPercent() : 100;
            List<Object> nativeParams = (List<Object>) XposedHelpers.callMethod(config, "getMixMultiShaderParams");
            if (nativeParams.size() < 4) return;
            ArrayList<Object> params = new ArrayList<>(nativeParams);
            for (int i = 2; i < 4; i++) {
                Object param = nativeParams.get(i);
                int mode = (Integer) XposedHelpers.callMethod(param, "getMode");
                int color = (Integer) XposedHelpers.callMethod(param, "getColor");
                params.set(i, XposedHelpers.newInstance(shaderParam, mode,
                        NotificationBackgroundBrightnessHooks.adjustColor(color, i - 2)));
            }
            submitShaderParams(drawable, params);
            int opacity = readBoolCached(NotificationBackgroundBrightnessHooks.OPACITY_ENABLED, false)
                    ? NotificationBackgroundBrightnessHooks.opacityPercent() : -1;
            if (brightness != lastNotificationDiagnostic || opacity != lastOpacityDiagnostic) {
                lastNotificationDiagnostic = brightness;
                lastOpacityDiagnostic = opacity;
                diagnostic("brightness applied: kind=" + kind + ", brightness=" + brightness
                        + ", opacity=" + opacity + ", layers=" + params.size());
            }
            return;
        }
        boolean adjustColors = tileColorAdjustEnabled();
        boolean filterEnabled = TileBackgroundSaturationHooks.isEnabled();
        if (!adjustColors && !filterEnabled) {
            TileBackgroundSaturationHooks.applyPassthrough(drawable, false);
            return;
        }
        List<Object> nativeParams = (List<Object>) XposedHelpers.callMethod(config, "getMixMultiShaderParams");
        if (nativeParams.size() < 4) {
            TileBackgroundSaturationHooks.applyPassthrough(drawable, false);
            return;
        }
        float[] affine = new float[]{-1f, 0f};
        ArrayList<Object> params = buildTileParams(nativeParams, filterEnabled ? affine : null);
        boolean replacedGlass = filterEnabled && affine[0] >= 0f;
        if (params != null) {
            submitShaderParams(drawable, params);
        }
        if (replacedGlass) {
            TileBackgroundSaturationHooks.applyGlass(drawable, affine[0], affine[1], true, false);
            if (!TileBackgroundSaturationHooks.isAvailable()) {
                ArrayList<Object> fallback = adjustColors
                        ? buildTileParams(nativeParams, null)
                        : new ArrayList<>(nativeParams);
                if (fallback != null) submitShaderParams(drawable, fallback);
            } else {
                synchronized (tileDrawableAffine) { tileDrawableAffine.put(drawable, affine); }
            }
        } else {
            TileBackgroundSaturationHooks.applyPassthrough(drawable, false);
        }
        if (adjustColors) {
            int brightness = readBoolCached("qs_bg_brightness_enabled", false)
                    ? percent("qs_bg_brightness_percent", 75) : 100;
            int opacity = readBoolCached("qs_bg_opacity_enabled", false) ? tileOpacityPercent() : -1;
            if (brightness != lastTileDiagnostic || opacity != lastTileOpacityDiagnostic) {
                lastTileDiagnostic = brightness;
                lastTileOpacityDiagnostic = opacity;
                diagnostic("brightness applied: kind=" + kind + ", brightness=" + brightness
                        + ", opacity=" + opacity + ", layers=" + nativeParams.size());
            }
        }
    }

    private static ArrayList<Object> buildTileParams(List<Object> nativeParams, float[] outAffine) {
        if (nativeParams.size() < 4) return null;
        Object p2 = nativeParams.get(2);
        Object p3 = nativeParams.get(3);
        int mode2 = (Integer) XposedHelpers.callMethod(p2, "getMode");
        int color2 = (Integer) XposedHelpers.callMethod(p2, "getColor");
        int mode3 = (Integer) XposedHelpers.callMethod(p3, "getMode");
        int color3 = (Integer) XposedHelpers.callMethod(p3, "getColor");
        if (tileColorAdjustEnabled()) {
            color2 = adjustTileColor(color2, 0);
            color3 = adjustTileColor(color3, 1);
        }
        ArrayList<Object> params = new ArrayList<>(nativeParams);
        if (outAffine != null && mode2 == 5 && mode3 == 3) {
            float[] computed = TileBackgroundEnhancement.computeGlassAffine(color2, color3);
            outAffine[0] = computed[0];
            outAffine[1] = computed[1];
            // Replace native LUMINOSITY(5) + DODGE_BG(3) with NONE(0) so AGSL runs our clean glass.
            params.set(2, XposedHelpers.newInstance(shaderParam, 0, 0));
            params.set(3, XposedHelpers.newInstance(shaderParam, 0, 0));
        } else {
            if (outAffine != null) outAffine[0] = -1f;
            params.set(2, XposedHelpers.newInstance(shaderParam, mode2, color2));
            params.set(3, XposedHelpers.newInstance(shaderParam, mode3, color3));
        }
        return params;
    }

    private static void submitShaderParams(Object drawable, Object params) {
        boolean previous = Boolean.TRUE.equals(applyingParams.get());
        applyingParams.set(true);
        try {
            XposedHelpers.callMethod(drawable, "setShaderBlendParams", params);
        } finally {
            applyingParams.set(previous);
        }
    }

    private static void markProxy(Object proxy, int kind) {
        Object config = XposedHelpers.callMethod(proxy, "getBlurConfig");
        Object mix = XposedHelpers.callMethod(config, "getPlatformMixConfig");
        if (kind == TILE) {
            markTileConfig(proxy, mix);
            return;
        }
        if (kind == NOTIFICATION) {
            Object view = XposedHelpers.callMethod(proxy, "getView");
            if (!(view instanceof View background)) return;
            // GroupOverlayContainerView lives inside NotificationChildrenContainer;
            // its row is an ancestor rather than the direct parent.
            View row = background;
            while (!notificationRow.isInstance(row)) {
                if (!(row.getParent() instanceof View parent)) return;
                row = parent;
            }
            if (XposedHelpers.getBooleanField(row, "mOnKeyguard")
                    && !Boolean.TRUE.equals(XposedHelpers.callMethod(row, "isHeadsUpState"))) {
                synchronized (MaterialBackgroundBrightnessHooks.class) { configs.remove(new Key(mix)); }
                return;
            }
        }
        mark(mix, kind);
    }

    private static void refreshNotificationProxy(Object proxy) {
        Object config = XposedHelpers.callMethod(proxy, "getBlurConfig");
        Object mix = XposedHelpers.callMethod(config, "getPlatformMixConfig");
        Integer before = kind(mix);
        WeakReference<Object> previous = notificationConfigs.get(proxy);
        if (previous == null || previous.get() != mix)
            notificationConfigs.put(proxy, new WeakReference<>(mix));
        boolean first = notificationProxies.put(proxy, true) == null;
        markProxy(proxy, NOTIFICATION);
        // The same background View/proxy is reused from heads-up to shade and
        // for later notifications. A newly installed config needs a fresh submission.
        if (first || previous == null || previous.get() != mix
                || !java.util.Objects.equals(before, kind(mix)))
            XposedHelpers.callMethod(proxy, "applyBlurConfig");
    }

    private static void markTileConfig(Object proxy, Object mix) {
        markTileConfig(proxy, mix, resolveProxyBlurDrawable(proxy));
    }

    private static void markTileConfig(Object proxy, Object mix, Object blurDrawable) {
        Object view = XposedHelpers.callMethod(proxy, "getView");
        boolean excluded;
        if (qsSeekBar.isInstance(view)) {
            excluded = isActiveSeekBarProxy(proxy, view);
        } else {
            Object owner = XposedHelpers.callStaticMethod(tileViewTags, "getMixColorDrawableTag", view);
            // Do not infer tile state from its tint: custom colors can be identical.
            excluded = !(owner instanceof Drawable drawable) || !adjustableTileBackground(drawable);
        }
        if (excluded) {
            synchronized (MaterialBackgroundBrightnessHooks.class) { configs.remove(new Key(mix)); }
            recordTileDrawableState(blurDrawable, false);
        } else {
            mark(mix, TILE);
            recordTileDrawableState(blurDrawable, true);
        }
    }

    private static void deoptimizeMethods(Class<?> clazz, String... names) {
        for (java.lang.reflect.Method method : clazz.getDeclaredMethods()) {
            for (String name : names) {
                if (method.getName().equals(name)) {
                    try { XposedBridge.deoptimize(method); } catch (Throwable ignored) {}
                }
            }
        }
    }

    private static boolean hasTileBlurRadiusWork() {
        if (!restoring && readBoolCached(KEY_QS_BLUR_RADIUS_ENABLED, false)) return true;
        synchronized (nativeTileBlurRadius) {
            return !nativeTileBlurRadius.isEmpty();
        }
    }

    private static boolean syncTileBlurRadius(Object proxy) {
        if (proxy == null) return false;
        try {
            return syncTileBlurRadiusConfig(XposedHelpers.callMethod(proxy, "getBlurConfig"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean syncTileBlurRadiusConfig(Object config) {
        if (config == null) return false;
        try {
            int current = ((Number) XposedHelpers.callMethod(config, "getBlurRadius")).intValue();
            boolean customEnabled = !restoring && readBoolCached(KEY_QS_BLUR_RADIUS_ENABLED, false);
            if (customEnabled) {
                int target = QsHooks.qsBackgroundBlurRadius();
                synchronized (nativeTileBlurRadius) {
                    if (!nativeTileBlurRadius.containsKey(config)) {
                        // If getDefaultBlurRadius hook already supplied the custom radius at construction,
                        // fall back to the stock tile blur radius (250) for restoration.
                        nativeTileBlurRadius.put(config, current == target ? DEFAULT_NATIVE_TILE_BLUR_RADIUS : current);
                    }
                }
                if (current == target) return false;
                XposedHelpers.setIntField(config, "blurRadius", target);
                return true;
            }
            Integer nativeRadius;
            synchronized (nativeTileBlurRadius) {
                nativeRadius = nativeTileBlurRadius.remove(config);
            }
            if (nativeRadius == null || current == nativeRadius) return false;
            XposedHelpers.setIntField(config, "blurRadius", nativeRadius);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object resolveProxyBlurDrawable(Object proxy) {
        if (proxy == null) return null;
        Object renderer = XposedHelpers.getObjectFieldIfExists(proxy, "platformBlurDrawable");
        if (renderer == null || (platformRenderer != null && !platformRenderer.isInstance(renderer))) return null;
        return XposedHelpers.getObjectFieldIfExists(renderer, "blurDrawable");
    }

    private static void syncProxyTileSaturation(Object proxy, Object drawable, boolean adjustable) {
        if (drawable == null) return;
        try {
            if (TileBackgroundSaturationHooks.needsSync(drawable, adjustable, restoring)) {
                XposedHelpers.callMethod(proxy, "applyBlurConfig");
            }
        } catch (Throwable ignored) {}
    }

    private static void recordTileDrawableState(Object drawable, boolean adjustable) {
        if (drawable == null) return;
        synchronized (tileDrawableState) {
            tileDrawableState.put(drawable, adjustable);
        }
    }

    private static Boolean getTileDrawableState(Object drawable) {
        if (drawable == null) return null;
        synchronized (tileDrawableState) {
            return tileDrawableState.get(drawable);
        }
    }

    private static boolean isTrackedTileDrawable(Object drawable, Integer kind) {
        return Integer.valueOf(TILE).equals(kind) || getTileDrawableState(drawable) != null;
    }

    private static Boolean resolveTileSaturationState(Object drawable, Object paramsList) {
        if (drawable == null) return null;
        Object config = null;
        if (paramsList != null) {
            WeakReference<Object> source;
            synchronized (MaterialBackgroundBrightnessHooks.class) {
                source = shaderSources.get(new Key(paramsList));
            }
            config = source == null ? null : source.get();
        }
        if (config != null) {
            Integer kind = kind(config);
            if (Integer.valueOf(TILE).equals(kind)) {
                synchronized (tileDrawableState) { tileDrawableState.put(drawable, Boolean.TRUE); }
                return Boolean.TRUE;
            }
            if (Integer.valueOf(NOTIFICATION).equals(kind)) {
                synchronized (tileDrawableState) { tileDrawableState.remove(drawable); }
                return null;
            }
        }
        return getTileDrawableState(drawable);
    }

    private static boolean isActiveTileState(int[] state) {
        for (int attr : state) if (attr == activeTileAttr || attr == inoperableTileAttr) return true;
        return false;
    }

    private static boolean adjustableTileBackground(Drawable drawable) {
        // In hollow mode the neutral whole-card backdrop follows the active
        // parent state; only the separate icon circle is the active foreground.
        return !isActiveTileState(drawable.getState()) || MergedRadiantHooks.iconOnlyBackground(drawable)
                || SeparateQsCardHooks.isCardBackground(drawable);
    }

    private static boolean tileColorAdjustEnabled() {
        return readBoolCached("qs_bg_brightness_enabled", false) || readBoolCached("qs_bg_opacity_enabled", false);
    }

    private static int tileOpacityPercent() {
        return Math.max(NotificationBackgroundBrightnessHooks.OPACITY_MIN,
                Math.min(100, readIntCached("qs_bg_opacity_percent", NotificationBackgroundBrightnessHooks.OPACITY_DEFAULT)));
    }

    private static int adjustTileColor(int color, int layer) {
        if (readBoolCached("qs_bg_brightness_enabled", false))
            color = NotificationBackgroundBrightnessHooks.scaleColor(color, percent("qs_bg_brightness_percent", 75));
        if (readBoolCached("qs_bg_opacity_enabled", false))
            color = (color & 0x00ffffff) | (NotificationBackgroundBrightnessHooks.opacityAlpha(tileOpacityPercent(), layer) << 24);
        return color;
    }

    private static boolean drawSolidTile(Drawable tile, Canvas canvas) {
        solidTiles.put(tile, true);
        if (restoring || !(readBoolCached("qs_bg_brightness_enabled", false)
                || readBoolCached("qs_bg_opacity_enabled", false)) || !adjustableTileBackground(tile)) return false;
        ColorDrawable fill = (ColorDrawable) XposedHelpers.getObjectField(tile, "colorDrawable");
        int color = fill.getColor();
        if ((color >>> 24) == 0 && fill.getColorFilter() == null) return false;
        Paint paint = (Paint) XposedHelpers.getObjectField(tile, "paint");
        paint.setColorFilter(fill.getColorFilter());
        // Solid backgrounds have one fill layer, so they use the first opacity.
        paint.setColor(adjustTileColor(color, 0));
        canvas.drawPath((Path) XposedHelpers.callMethod(tile, "getPath"), paint);
        // Leave the ColorDrawable and animation endpoints native.
        return true;
    }

    private static boolean isActiveSeekBarProxy(Object proxy, Object view) {
        Object active = XposedHelpers.getObjectField(view, "activeMixColorDrawable");
        return active != null && XposedHelpers.callMethod(active, "getViewBlurProxy") == proxy;
    }

    private static void refreshGroupHeader(Object renderer, View row) {
        Object mix = XposedHelpers.getObjectField(renderer, "currentBlurMixConfig");
        if (!shaderMix.isInstance(mix)) return;
        if (restoring || !NotificationBackgroundBrightnessHooks.materialEnabled()
                || (XposedHelpers.getBooleanField(row, "mOnKeyguard")
                && !Boolean.TRUE.equals(XposedHelpers.callMethod(row, "isHeadsUpState")))) {
            synchronized (MaterialBackgroundBrightnessHooks.class) { configs.remove(new Key(mix)); }
            Object drawable = XposedHelpers.getObjectField(renderer, "blurDrawable");
            XposedHelpers.callMethod(drawable, "setShaderBlendParams", XposedHelpers.callMethod(mix, "getMixMultiShaderParams"));
        } else {
            mark(mix, NOTIFICATION);
            applyToRenderer(renderer, mix, 1f);
        }
        row.invalidate();
    }
    private static void refreshGroupHeaders() {
        for (var entry : new ArrayList<>(groupHeaderRenderers.entrySet())) {
            View row = entry.getValue().get();
            if (row == null) continue;
            try { refreshGroupHeader(entry.getKey(), row); }
            catch (Throwable error) { log("group header brightness refresh failed: " + error); }
        }
    }

    private static int percent(String key, int fallback) { return Math.max(50, Math.min(100, readIntCached(key, fallback))); }
    static void refresh() {
        String settings = (readBoolCached("qs_bg_brightness_enabled", false) ? "on:" + percent("qs_bg_brightness_percent", 75) : "off")
                + ":" + (readBoolCached("qs_bg_opacity_enabled", false) ? "on:" + tileOpacityPercent() : "off")
                + ":" + (TileBackgroundSaturationHooks.isEnabled() ? "on:" + TileBackgroundSaturationHooks.currentPercent() : "off")
                + ":" + (readBoolCached(KEY_QS_BLUR_RADIUS_ENABLED, false)
                    ? "on:" + QsHooks.qsBackgroundBlurRadius() : "off")
                + ":" + (readBoolCached(NotificationBackgroundBrightnessHooks.ENABLED, false)
                    ? "on:" + NotificationBackgroundBrightnessHooks.brightnessPercent() : "off")
                + ":" + (readBoolCached(NotificationBackgroundBrightnessHooks.OPACITY_ENABLED, false)
                    ? "on:" + NotificationBackgroundBrightnessHooks.opacityPercent() : "off");
        if (settings.equals(lastSettings)) return;
        lastSettings = settings;
        new Handler(Looper.getMainLooper()).post(() -> {
            TileBackgroundSaturationHooks.clearIfDisabled(restoring);
            refreshProxies(tileProxies, TILE);
            refreshActiveSliderProxies();
            if (!restoring && TileBackgroundSaturationHooks.isEnabled()) {
                ArrayList<Map.Entry<Object, Boolean>> tracked;
                synchronized (tileDrawableState) {
                    tracked = new ArrayList<>(tileDrawableState.entrySet());
                }
                for (Map.Entry<Object, Boolean> entry : tracked) {
                    Object drawable = entry.getKey();
                    Boolean adjustable = entry.getValue();
                    if (drawable == null || adjustable == null) continue;
                    if (Boolean.TRUE.equals(adjustable)) {
                        float[] affine;
                        synchronized (tileDrawableAffine) { affine = tileDrawableAffine.get(drawable); }
                        if (affine != null) {
                            TileBackgroundSaturationHooks.applyGlass(drawable, affine[0], affine[1], true, false);
                        }
                    } else {
                        TileBackgroundSaturationHooks.applyPassthrough(drawable, false);
                    }
                }
            }
            refreshProxies(notificationProxies, NOTIFICATION);
            refreshGroupHeaders();
            for (Drawable tile : new ArrayList<>(solidTiles.keySet())) if (tile != null) tile.invalidateSelf();
            NotificationBackgroundBrightnessHooks.refreshMaterialConfigs();
        });
    }
    private static void refreshProxies(WeakHashMap<Object, Boolean> proxies, int kind) {
        for (Object proxy : new ArrayList<>(proxies.keySet())) {
            try {
                if (kind == TILE) syncTileBlurRadius(proxy);
                markProxy(proxy, kind);
                XposedHelpers.callMethod(proxy, "applyBlurConfig");
                Object view = XposedHelpers.callMethod(proxy, "getView");
                if (view instanceof View owner) owner.invalidate();
            } catch (Throwable error) { log("background brightness refresh failed: " + error); }
        }
    }

    private static void refreshActiveSliderProxies() {
        for (Object proxy : new ArrayList<>(activeSliderProxies.keySet())) {
            try {
                if (syncTileBlurRadius(proxy)) {
                    XposedHelpers.callMethod(proxy, "applyBlurConfig");
                    Object view = XposedHelpers.callMethod(proxy, "getView");
                    if (view instanceof View owner) owner.invalidate();
                }
            } catch (Throwable error) { log("active slider blur radius refresh failed: " + error); }
        }
    }
    static Object capture() {
        ArrayList<Object[]> headers = new ArrayList<>();
        for (var entry : groupHeaderRenderers.entrySet()) {
            View row = entry.getValue().get();
            if (row != null) headers.add(new Object[]{entry.getKey(), row});
        }
        return new Object[]{tileProxies.keySet().toArray(), notificationProxies.keySet().toArray(), headers.toArray(), solidTiles.keySet().toArray()};
    }
    static void restore(Object state) {
        restoring = false;
        if (state instanceof Object[] groups) {
            if (groups.length >= 2 && groups[0] instanceof Object[] tiles && groups[1] instanceof Object[] notifications) {
                for (Object proxy : tiles) if (proxy != null) tileProxies.put(proxy, true);
                for (Object proxy : notifications) if (proxy != null) notificationProxies.put(proxy, true);
                if (groups.length > 2 && groups[2] instanceof Object[] headers)
                    for (Object header : headers)
                        if (header instanceof Object[] pair && pair.length == 2 && pair[1] instanceof View row)
                            groupHeaderRenderers.put(pair[0], new WeakReference<>(row));
                if (groups.length > 3 && groups[3] instanceof Object[] solids)
                    for (Object solid : solids) if (solid instanceof Drawable tile) solidTiles.put(tile, true);
            } else for (Object proxy : groups) if (proxy != null) tileProxies.put(proxy, true);
        }
        lastSettings = null;
    }
    static void cleanup() {
        restoring = true;
        TileBackgroundSaturationHooks.cleanup();
        refreshProxies(tileProxies, TILE);
        refreshActiveSliderProxies();
        refreshProxies(notificationProxies, NOTIFICATION);
        refreshGroupHeaders();
        groupHeaderRenderers.clear();
        tileProxies.clear();
        synchronized (tileDrawableState) { tileDrawableState.clear(); }
        synchronized (tileDrawableAffine) { tileDrawableAffine.clear(); }
        synchronized (nativeTileBlurRadius) { nativeTileBlurRadius.clear(); }
        activeSliderProxies.clear();
        notificationProxies.clear();
        notificationConfigs.clear();
        for (Drawable tile : new ArrayList<>(solidTiles.keySet())) if (tile != null) tile.invalidateSelf();
        solidTiles.clear();
        synchronized (MaterialBackgroundBrightnessHooks.class) { configs.clear(); shaderSources.clear(); }
    }
    private static void diagnostic(String message) {
        android.util.Log.e("ColorOSMod-Material", message);
        XposedBridge.log("material " + message);
    }
    private MaterialBackgroundBrightnessHooks() {}
}
