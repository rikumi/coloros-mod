package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.TextView;
import com.rikumi.colorosmod.xposed.*;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Corner radius of the ColorOS 15/16 long-press menu. Its legacy popup builds the panel from
 * the launcher dialog radius and per-item backgrounds; ColorOS 17 uses PopupMenuPresenter and
 * does not read these values, so the setting is hidden there.
 */
final class LauncherPopupCornerHooks {
    private static final ThreadLocal<Integer> BUILDING = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Float> BUILDING_DENSITY = new ThreadLocal<>();
    private static final Set<View> POPUPS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<View, View> SUBMENUS = new WeakHashMap<>();
    private static final Map<View, OutlineState> OUTLINES = new WeakHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean active = true;
    private static boolean reported;

    static void hook(XC_LoadPackage.LoadPackageParam lp) {
        if (Build.VERSION.SDK_INT >= 37) {
            active = false;
            return;
        }
        active = true;
        try {
            Class<?> popup = XposedHelpers.findClass(
                    "com.android.launcher3.popup.OplusPopupContainerWithArrow", lp.classLoader);
            // The legacy popup assigns its radius while the constructor (including ArrowPopup's
            // superclass constructor) runs, before a View or Context field is available here.
            XposedBridge.hookAllConstructors(popup, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Object context = p.args.length == 0 ? null : p.args[0];
                    if (context instanceof Context) {
                        BUILDING_DENSITY.set(((Context) context).getResources()
                                .getDisplayMetrics().density);
                    }
                    BUILDING.set(BUILDING.get() + 1);
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    int depth = BUILDING.get() - 1;
                    if (depth <= 0) {
                        BUILDING.remove();
                        BUILDING_DENSITY.remove();
                    } else {
                        BUILDING.set(depth);
                    }
                }
            });
            hookDialogRadius(lp.classLoader);
            hookGradientRadius();
            XposedHelpers.findAndHookDeclaredMethod(popup, "onAttachedToWindow",
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            if (!active) return;
                            View view = (View) p.thisObject;
                            POPUPS.add(view);
                            view.post(() -> apply(view));
                        }
                    });
            log("HOOK OK launcher popup corner radius (ColorOS 15/16)");
        } catch (Throwable error) {
            log("launcher popup corner radius unavailable: " + error);
        }
    }

    private static void hookDialogRadius(ClassLoader loader) {
        try {
            Class<?> themes = XposedHelpers.findClass(
                    "com.android.launcher3.util.Themes", loader);
            XposedBridge.hookAllMethods(themes, "getDialogCornerRadius", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (active && BUILDING.get() > 0 && enabled()
                            && p.getResult() instanceof Float) {
                        p.setResult(radiusPx());
                    }
                }
            });
        } catch (Throwable error) {
            // The drawable and outline paths below still cover launchers without this helper.
        }
    }

    private static void hookGradientRadius() {
        try {
            XposedHelpers.findAndHookMethod(GradientDrawable.class, "setCornerRadii",
                    float[].class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (!active || BUILDING.get() == 0 || !enabled()
                                    || !(p.args[0] instanceof float[] radii)) return;
                            p.args[0] = adjustRadii(radii, radiusPx());
                        }
                    });
            XposedHelpers.findAndHookMethod(GradientDrawable.class, "setCornerRadius",
                    float.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (!active || BUILDING.get() == 0 || !enabled()) return;
                            float nativeRadius = (Float) p.args[0];
                            if (nativeRadius > 0f) p.args[0] = radiusPx();
                        }
                    });
        } catch (Throwable error) {
            report(error);
        }
    }

    private static float[] adjustRadii(float[] radii, float radius) {
        float largest = 0f;
        for (float value : radii) largest = Math.max(largest, value);
        if (largest <= 0f || Math.abs(largest - radius) < 0.01f) return radii;
        float[] changed = radii.clone();
        for (int i = 0; i < changed.length; i++) {
            if (Math.abs(changed[i] - largest) < 0.01f) changed[i] = radius;
        }
        return changed;
    }

    private static void apply(View popup) {
        if (!active || popup == null || !enabled()) return;
        float density = popup.getResources().getDisplayMetrics().density;
        View content = popupContent(popup);
        float contentRadius = visualRadiusPx(density);
        boolean changed;
        if (content == null || content == popup) {
            content = popup;
            changed = applyDrawable(popup.getBackground(), contentRadius);
        } else {
            changed = applyDrawable(popup.getBackground(), radiusPx(density));
            changed |= applyDrawable(content.getBackground(), contentRadius);
        }
        if (content instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child instanceof ImageView || child instanceof TextView) continue;
                changed |= applyDrawable(child.getBackground(), contentRadius);
            }
        }
        // Custom Oplus drawables may not expose a radius setter. Clip the panel content then,
        // keeping the arrow (a sibling of the content) untouched.
        if (content != popup && (!changed || content.getClipToOutline())) {
            clipOutline(content, contentRadius);
        }
    }

    static void applyToSubMenu(View wrapper, View content) {
        if (!active || !enabled() || wrapper == null || content == null) return;
        SUBMENUS.put(wrapper, content);
        float density = content.getResources().getDisplayMetrics().density;
        float contentRadius = visualRadiusPx(density);
        applyDrawable(wrapper.getBackground(), radiusPx(density));
        boolean changed = applyDrawable(content.getBackground(), contentRadius);
        // The submenu list view is scaled by KEY_SHRINK_POPUP_MENU, so enlarge its corners by
        // the same factor before the scale is applied.
        if (!changed || content.getClipToOutline()) clipOutline(content, contentRadius);
    }

    private static View popupContent(View popup) {
        for (String name : new String[] { "mAllPopupShortcutContainer", "mContent",
                "mPopupContent", "mShortcutContainer" }) {
            try {
                Object value = XposedHelpers.getObjectField(popup, name);
                if (value instanceof View view && view != popup) return view;
            } catch (Throwable ignored) { /* Try the next field. */ }
        }
        return null;
    }

    private static boolean applyDrawable(Drawable drawable, float radius) {
        if (drawable == null || radius <= 0f) return false;
        try {
            if (drawable instanceof GradientDrawable gradient) {
                float[] radii = gradient.getCornerRadii();
                if (radii != null) {
                    float[] changed = adjustRadii(radii, radius);
                    if (changed == radii) return false;
                    gradient.setCornerRadii(changed);
                    return true;
                }
                float nativeRadius = gradient.getCornerRadius();
                if (nativeRadius > 0f && Math.abs(nativeRadius - radius) >= 0.01f) {
                    gradient.setCornerRadius(radius);
                    return true;
                }
                return false;
            }
            if (drawable instanceof LayerDrawable layer) {
                boolean changed = false;
                for (int i = 0; i < layer.getNumberOfLayers(); i++) {
                    changed |= applyDrawable(layer.getDrawable(i), radius);
                }
                return changed;
            }
            return setCustomRadius(drawable, radius);
        } catch (Throwable error) {
            report(error);
            return false;
        }
    }

    private static boolean setCustomRadius(Drawable drawable, float radius) {
        for (String name : new String[] { "setRadius", "setCornerRadius" }) {
            try {
                Method method = findMethod(drawable.getClass(), name, float.class);
                if (method == null) continue;
                method.invoke(drawable, radius);
                drawable.invalidateSelf();
                return true;
            } catch (Throwable ignored) { /* Try the next shape. */ }
        }
        try {
            Method method = findMethod(drawable.getClass(), "setCornerRadii", float[].class);
            if (method != null) {
                method.invoke(drawable, (Object) new float[] { radius, radius, radius, radius,
                        radius, radius, radius, radius });
                drawable.invalidateSelf();
                return true;
            }
        } catch (Throwable ignored) { /* Try radius fields. */ }
        for (String name : new String[] { "mRadius", "radius", "mCornerRadius", "cornerRadius" }) {
            try {
                Field field = findField(drawable.getClass(), name);
                if (field == null) continue;
                if (field.getType() == float.class) {
                    field.setFloat(drawable, radius);
                } else if (field.getType() == int.class) {
                    field.setInt(drawable, Math.round(radius));
                } else {
                    continue;
                }
                drawable.invalidateSelf();
                return true;
            } catch (Throwable ignored) { /* Try the next field. */ }
        }
        return false;
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... parameters) {
        for (Class<?> current = type; current != null && current != Object.class;
                current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name, parameters);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) { /* Continue up the hierarchy. */ }
        }
        return null;
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null && current != Object.class;
                current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) { /* Continue up the hierarchy. */ }
        }
        return null;
    }

    private static void clipOutline(View view, float radius) {
        OutlineState state = OUTLINES.get(view);
        if (state == null) {
            state = new OutlineState(view.getOutlineProvider(), view.getClipToOutline());
            OUTLINES.put(view, state);
            view.setClipToOutline(true);
        }
        state.radius = radius;
        if (view.getOutlineProvider() != state) view.setOutlineProvider(state);
        view.invalidateOutline();
    }

    static void onSettingsSnapshotPublished(Map<String, Integer> settings) {
        if (!active || !enabled()) return;
        if (POPUPS.isEmpty() && SUBMENUS.isEmpty()) return;
        MAIN.post(() -> {
            for (View view : new ArrayList<>(POPUPS)) apply(view);
            for (Map.Entry<View, View> entry : new ArrayList<>(SUBMENUS.entrySet())) {
                applyToSubMenu(entry.getKey(), entry.getValue());
            }
        });
    }

    static void cleanup() {
        active = false;
        for (Map.Entry<View, OutlineState> entry : new ArrayList<>(OUTLINES.entrySet())) {
            View view = entry.getKey();
            OutlineState state = entry.getValue();
            if (view.getOutlineProvider() == state) view.setOutlineProvider(state.original);
            view.setClipToOutline(state.clipToOutline);
            view.invalidateOutline();
        }
        OUTLINES.clear();
        POPUPS.clear();
        SUBMENUS.clear();
        BUILDING.remove();
        BUILDING_DENSITY.remove();
    }

    static boolean enabled() {
        return active && readBoolCached(KEY_LAUNCHER_POPUP_CORNER_ENABLED, false);
    }

    private static int radiusDp() {
        return Math.max(LAUNCHER_POPUP_CORNER_RADIUS_DP_MIN,
                Math.min(LAUNCHER_POPUP_CORNER_RADIUS_DP_MAX,
                        readIntCached(KEY_LAUNCHER_POPUP_CORNER_RADIUS_DP,
                                LAUNCHER_POPUP_CORNER_RADIUS_DP_DEFAULT)));
    }

    private static float radiusPx() {
        Float density = BUILDING_DENSITY.get();
        return visualRadiusPx(density == null
                ? Resources.getSystem().getDisplayMetrics().density : density);
    }

    private static float radiusPx(float density) {
        return radiusDp() * density;
    }

    private static float visualRadiusPx(float density) {
        return radiusPx(density) / popupScale();
    }

    private static float popupScale() {
        if (!readBoolCached(KEY_SHRINK_POPUP_MENU, false)) return 1f;
        int percent = Math.max(0, Math.min(20,
                readIntCached(KEY_POPUP_SCALE_PERCENT, POPUP_SHRINK_PERCENT_DEFAULT)));
        return 1f - percent / 100f;
    }

    private static void report(Throwable error) {
        if (reported) return;
        reported = true;
        log("launcher popup corner radius error: " + error);
    }

    private static final class OutlineState extends ViewOutlineProvider {
        final ViewOutlineProvider original;
        final boolean clipToOutline;
        float radius;

        OutlineState(ViewOutlineProvider original, boolean clipToOutline) {
            this.original = original;
            this.clipToOutline = clipToOutline;
        }

        @Override public void getOutline(View view, Outline outline) {
            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
        }
    }

    private LauncherPopupCornerHooks() {}
}
