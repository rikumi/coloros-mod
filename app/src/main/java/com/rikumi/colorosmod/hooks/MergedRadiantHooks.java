package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.LayoutInflater;
import android.view.Gravity;
import android.util.TypedValue;
import android.text.TextUtils;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextSwitcher;
import android.widget.TextView;
import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.WeakHashMap;

public final class MergedRadiantHooks {
    private static Class<?> highlightClass, normalClass, blurProvider, seekBarBlurManager, colorUtil, iconColorState, tileState, qsHelper;
    private static Class<?> volumeIconClass, colorfulUtil, lottieViewClass, lottieDrawableClass;
    private static final float VOLUME_UNMUTE_GRAY_ALPHA = 0.7f;
    private static java.lang.reflect.Method themeAccentColor;
    private static int activeAttr, inactiveAttr, inoperableAttr, unavailableAttr;
    private static boolean restoring, settingTint;
    private static boolean activeBlurAvailable;
    private static boolean activeBlurModern7Arg;
    private static boolean activeBlurHasMirrorScale;
    private static final WeakHashMap<View, Card> cards = new WeakHashMap<>();
    private static final WeakHashMap<View, WeakReference<Object>> icons = new WeakHashMap<>();
    private static final WeakHashMap<Object, ColorStateList> nativeTints = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> volumeIcons = new WeakHashMap<>();
    private static final HashMap<Integer, ColorStateList> tints = new HashMap<>();
    private static final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Runnable refreshTask = MergedRadiantHooks::refreshNow;

    static void hook(XC_LoadPackage.LoadPackageParam pkg) {
        try {
            highlightClass = XposedHelpers.findClass("com.oplus.systemui.qs.base.tile.OplusQSHighlightTileView", pkg.classLoader);
            normalClass = XposedHelpers.findClass("com.oplus.systemui.qs.base.tile.OplusQSTileBaseView", pkg.classLoader);
            if (android.os.Build.VERSION.SDK_INT == 35) {
                tileState = XposedHelpers.findClass("com.android.systemui.plugins.qs.QSTile$State", pkg.classLoader);
                LegacyMergedHollowHooks.hook(pkg);
                LegacyRadiantTrackHooks.hook(pkg);
                return;
            }
            blurProvider = XposedHelpers.findClass("com.oplusos.systemui.common.util.QSBlurConfigProvider", pkg.classLoader);
            activeBlurHasMirrorScale = false;
            try {
                XposedHelpers.findMethodExact(blurProvider, "getSeekBarActiveBlurConfig", boolean.class);
            } catch (NoSuchMethodError legacyUnavailable) {
                XposedHelpers.findMethodExact(blurProvider, "getSeekBarActiveBlurConfig", boolean.class, float.class);
                activeBlurHasMirrorScale = true;
            }
            activeBlurAvailable = false;
            activeBlurModern7Arg = false;
            try {
                seekBarBlurManager = XposedHelpers.findClass("com.oplus.systemui.qs.base.util.QsSeekBarBlurManager", pkg.classLoader);
                if (XposedHelpers.findMethodExactIfExists(seekBarBlurManager, "getSeekBarActiveDrawable",
                        View.class, android.graphics.Rect.class, float.class, float.class,
                        boolean.class, boolean.class, float.class) != null) {
                    activeBlurModern7Arg = true;
                    activeBlurAvailable = true;
                } else {
                    XposedHelpers.findMethodBestMatch(seekBarBlurManager, "getSeekBarActiveDrawable", View.class);
                    activeBlurAvailable = true;
                }
            } catch (Throwable t) { log("radiant active blur unavailable; using solid circle: " + t); }
            colorUtil = XposedHelpers.findClass("com.oplus.systemui.qs.base.util.QsColorUtil", pkg.classLoader);
            hookThemeAccent(pkg.classLoader);
            qsHelper = XposedHelpers.findClass("com.oplus.systemui.qs.helper.QSFragmentHelper", pkg.classLoader);
            iconColorState = XposedHelpers.findClass("com.oplus.systemui.qs.base.res.model.TileIconColorState", pkg.classLoader);
            volumeIconClass = XposedHelpers.findClass("com.oplus.systemui.qs.base.seek.OplusQsVolumeIconView", pkg.classLoader);
            colorfulUtil = XposedHelpers.findClass("com.oplus.systemui.qs.base.util.QsColorfulConfigUtil", pkg.classLoader);
            lottieViewClass = XposedHelpers.findClass("com.oplus.systemui.qs.base.tile.QSLottieAnimationView", pkg.classLoader);
            lottieDrawableClass = XposedHelpers.findClassIfExists("com.airbnb.lottie.LottieDrawable", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod(volumeIconClass, "getUnMuteIconColor", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    View icon = (View) p.thisObject;
                    if (!merged(icon)) return;
                    volumeIcons.put(icon, true);
                    if (restoring) return;
                    int blue = (Integer) XposedHelpers.getStaticObjectField(colorfulUtil, "QS_COLORFUL_ICON_ACTIVE_BLUE_COLOR");
                    if (p.getResult() instanceof Integer color && color == blue)
                        p.setResult(XposedHelpers.getStaticObjectField(colorUtil, "BRIGHTNESS_ICON_BG_LIGHT_COLOR"));
                }
            });
            Class<?> colorfulConfigClass = XposedHelpers.findClass(
                    "com.oplus.systemui.qs.base.tile.QSLottieAnimationView$ColorfulConfig", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod(lottieViewClass, "setTintColorfulConfig",
                    String.class, colorfulConfigClass, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (restoring || !(p.thisObject instanceof View icon)
                                    || !volumeIconClass.isInstance(icon) || !merged(icon)) return;
                            volumeIcons.put(icon, true);
                            Object replaced = adjustVolumeLottieConfig(icon, p.args[1], false);
                            if (replaced != null) p.args[1] = replaced;
                        }
                    });
            Class<?> volumeState = XposedHelpers.findClass("com.android.systemui.plugins.qs.QSVolume$VolumeState", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod(volumeIconClass, "getAlpha", volumeState, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (restoring || !(p.thisObject instanceof View icon) || !merged(icon)) return;
                    volumeIcons.put(icon, true);
                    if (p.getResult() instanceof Float alpha && alpha > VOLUME_UNMUTE_GRAY_ALPHA)
                        p.setResult(VOLUME_UNMUTE_GRAY_ALPHA);
                }
            });
            deoptimizeVolumeIconCallers(pkg.classLoader);
            XposedBridge.hookAllMethods(volumeIconClass, "updateIconState", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    View icon = (View) p.thisObject;
                    if (!merged(icon)) return;
                    volumeIcons.put(icon, true);
                    if (!restoring) syncVolumeRouteConfigs(icon, false);
                }
            });
            Class<?> triple = XposedHelpers.findClass("kotlin.Triple", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.base.res.drawable.MixColorTileDrawable",
                    pkg.classLoader, "updateColor", triple, boolean.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            Drawable drawable = (Drawable) p.thisObject;
                            View tile = tileOwner(drawableOwner(drawable));
                            if (tile == null || !enabled(tile) || circleEnabled(tile)) return;
                            boolean active = false;
                            for (int state : drawable.getState())
                                if (state == activeAttr || state == inoperableAttr) active = true;
                            if (!active) return;
                            boolean night = tile.getResources().getConfiguration().isNightModeActive();
                            Object config;
                            if (activeBlurHasMirrorScale) {
                                // ColorOS 17 新增镜像缩放参数，沿用本次原生磁贴配置，
                                // 只替换激活态配色，不改变材质的缩放效果。
                                Object original = XposedHelpers.callMethod(p.args[0], "getFirst");
                                float mirror = ((Number) XposedHelpers.callMethod(original, "getMirrorScale")).floatValue();
                                config = XposedHelpers.callStaticMethod(blurProvider,
                                        "getSeekBarActiveBlurConfig", night, mirror);
                            } else {
                                config = XposedHelpers.callStaticMethod(blurProvider,
                                        "getSeekBarActiveBlurConfig", night);
                            }
                            p.args[0] = XposedHelpers.newInstance(triple, config, 0,
                                    XposedHelpers.callMethod(p.args[0], "getThird"));
                        }
                    });
            Class<?> flags = XposedHelpers.findClass("com.oplus.systemui.qs.base.res.model.TileViewFlag", pkg.classLoader);
            activeAttr = attr(flags, "Active"); inactiveAttr = attr(flags, "Inactive");
            inoperableAttr = attr(flags, "Inoperable"); unavailableAttr = attr(flags, "Unavailable");
            XposedHelpers.findAndHookDeclaredMethod(highlightClass, "init", View.OnClickListener.class,
                    View.OnClickListener.class, View.OnLongClickListener.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            View tile = (View) p.thisObject;
                            bind(tile);
                            Card card = cards.get(tile);
                            View.OnClickListener primary = (View.OnClickListener) p.args[0];
                            View.OnClickListener secondary = (View.OnClickListener) p.args[1];
                            card.primary = new WeakReference<>(primary);
                            card.secondary = new WeakReference<>(secondary);
                            p.args[0] = routedClick(tile, card, primary, secondary);
                        }
                    });
            XposedHelpers.findAndHookDeclaredMethod(View.class, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    View tile = (View) p.thisObject;
                    if (!highlightClass.isInstance(tile) || !circleEnabled(tile)) return;
                    Card card = cards.get(tile);
                    MotionEvent event = (MotionEvent) p.args[0];
                    if (card == null) return;
                    if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                        card.circleClick = false;
                        return;
                    }
                    if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return;
                    View circle = card.circle == null ? null : card.circle.get();
                    if (circle == null || !(circle.getParent() instanceof View frame)) { card.circleClick = false; return; }
                    float dx = event.getX() - frame.getX() - circle.getX() - circle.getWidth() / 2f;
                    float dy = event.getY() - frame.getY() - circle.getY() - circle.getHeight() / 2f;
                    float radius = circle.getWidth() / 2f;
                    card.circleClick = dx * dx + dy * dy <= radius * radius;
                }
            });
            Class<?> state = XposedHelpers.findClass("com.android.systemui.plugins.qs.QSTile$State", pkg.classLoader);
            tileState = state;
            Class<?> proxy = XposedHelpers.findClass("com.oplus.systemui.qs.base.res.widget.QSIconViewProxy", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod(proxy, "setTintList", ColorStateList.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    View icon = (View) XposedHelpers.getObjectField(p.thisObject, "iconHostView");
                    if (!merged(icon)) return;
                    icons.put(icon, new WeakReference<>(p.thisObject));
                    if (!settingTint) nativeTints.put(p.thisObject, (ColorStateList) p.args[0]);
                    if (enabled(icon) || circleEnabled(icon)) p.args[0] = tintForIcon(icon);
                }
            });
            XposedHelpers.findAndHookDeclaredMethod(proxy, "setIcon", state, boolean.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    View icon = (View) XposedHelpers.getObjectField(p.thisObject, "iconHostView");
                    if (!merged(icon)) return;
                    icons.put(icon, new WeakReference<>(p.thisObject));
                    if (!nativeTints.containsKey(p.thisObject))
                        nativeTints.put(p.thisObject, (ColorStateList) XposedHelpers.getObjectField(p.thisObject, "tintList"));
                    if (enabled(icon) || circleEnabled(icon)) setTint(p.thisObject,
                            tint(enabled(icon) ? XposedHelpers.getIntField(p.args[0], "colorfulConfig") : Color.WHITE));
                }
            });
            XposedHelpers.findAndHookDeclaredMethod(highlightClass, "handleStateChanged", state, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    View tile = (View) p.thisObject;
                    if (merged(tile)) bind(tile);
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    View tile = (View) p.thisObject;
                    if (merged(tile)) updateCard(tile);
                }
            });
            XposedHelpers.findAndHookDeclaredMethod(highlightClass, "onDrawableUpdate", java.util.List.class,
                    boolean.class, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            View tile = (View) p.thisObject;
                            if (merged(tile)) { bind(tile); updateCard(tile); }
                        }
                    });
            for (String name : new String[]{"MixColorTileDrawable", "GradientTileDrawable"})
                XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.base.res.drawable." + name,
                        pkg.classLoader, "onStateChange", int[].class, new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam p) {
                                if (!iconOnlyBackground((Drawable) p.thisObject)) return;
                                int[] source = (int[]) p.args[0];
                                int[] result = source.clone();
                                for (int i = 0; i < result.length; i++)
                                    if (result[i] == activeAttr || result[i] == inoperableAttr) result[i] = inactiveAttr;
                                p.args[0] = result;
                            }
                        });
            log("HOOK OK merged control center radiant style");
        } catch (Throwable t) { log("HOOK FAIL merged control center radiant style: " + t); }
    }

    private static int attr(Class<?> flags, String name) {
        return (Integer) XposedHelpers.callMethod(XposedHelpers.getStaticObjectField(flags, name), "getAttr");
    }

    static boolean merged(View view) {
        for (View current = view; current != null; current = current.getParent() instanceof View parent ? parent : null) {
            String name = current.getClass().getName();
            if (name.equals("com.oplus.systemui.qs.OplusQSTileMediaContainer")
                    || QsClassCompat.matches(current.getClass(), "com.oplus.systemui.qs.widget.OplusHeaderTileLayout")
                    || QsClassCompat.matches(current.getClass(), "com.android.systemui.qs.TileLayout")
                    || QsClassCompat.matches(current.getClass(), "com.android.systemui.qs.SideLabelTileLayout")) return true;
        }
        return false;
    }
    static boolean enabled(View view) {
        return !restoring && readBoolCached(KEY_QS_MERGED_HOLLOW, false)
                && readBoolCached(KEY_QS_MERGED_RADIANT, false) && merged(view);
    }
    static boolean circleEnabled(View view) {
        if (restoring || !readBoolCached(KEY_QS_MERGED_HOLLOW, false) || !merged(view)) return false;
        View tile = tileOwner(view);
        return tile != null && highlightClass.isInstance(tile);
    }
    static View tileOwner(View view) {
        for (View current = view; current != null; current = current.getParent() instanceof View parent ? parent : null)
            if (highlightClass != null && (highlightClass.isInstance(current) || normalClass.isInstance(current))) return current;
        return null;
    }
    private static View drawableOwner(Drawable drawable) {
        if (drawable.getClass().getSimpleName().equals("MixColorTileDrawable")) {
            Object blur = XposedHelpers.getObjectField(drawable, "autoBlurDrawable");
            Object proxy = XposedHelpers.callMethod(blur, "getViewBlurProxy");
            return (View) XposedHelpers.callMethod(proxy, "getView");
        }
        Drawable.Callback callback = drawable.getCallback();
        for (int i = 0; callback instanceof Drawable parent && i < 12; i++) callback = parent.getCallback();
        return callback instanceof View view ? view : null;
    }
    static boolean iconOnlyBackground(Drawable drawable) {
        if (restoring || !readBoolCached(KEY_QS_MERGED_HOLLOW, false)) return false;
        View owner = drawableOwner(drawable), tile = tileOwner(owner);
        return tile != null && highlightClass.isInstance(tile) && circleEnabled(tile)
                && owner == XposedHelpers.getObjectField(tile, "mBg");
    }
    static Integer activeBackground(Drawable drawable) {
        if (restoring || !readBoolCached(KEY_QS_MERGED_RADIANT, false)) return null;
        View tile = tileOwner(drawableOwner(drawable));
        return tile != null && enabled(tile) && !circleEnabled(tile)
                ? (drawable.getClass().getSimpleName().equals("MixColorTileDrawable") ? 0 : activeWhite(tile)) : null;
    }
    private static int activeWhite(View view) {
        if (android.os.Build.VERSION.SDK_INT == 35) return LegacyMergedHollowHooks.activeWhite(view);
        // Match OplusQsVerticalSeekBar.updateColor when mix-color rendering is unavailable.
        boolean theme = (Boolean) XposedHelpers.callStaticMethod(colorUtil, "isGlobalThemeApplied", view.getContext());
        boolean dark = (Boolean) XposedHelpers.callStaticMethod(colorUtil, "isNeedDarkThemeColor", view.getContext(), false);
        boolean lightIcons = (Boolean) XposedHelpers.callStaticMethod(colorUtil, "isIconNeedUseLightColor", view.getContext(), false);
        boolean nightIcons = (Boolean) XposedHelpers.callStaticMethod(colorUtil, "isIconNeedUseLightColorWhenDarkMode", view.getContext(), false);
        if (dark || (!theme && (lightIcons || nightIcons)))
            return (Integer) XposedHelpers.getStaticObjectField(colorUtil, "QS_TILE_BG_INACTIVE_COLOR");
        int id = view.getResources().getIdentifier("status_bar_qs_brightness_slider_progress_color", "color", "com.android.systemui");
        return view.getContext().getColor(id);
    }
    private static void hookThemeAccent(ClassLoader loader) {
        if (android.os.Build.VERSION.SDK_INT < 37) return;
        Class<?> pool = XposedHelpers.findClassIfExists("com.oplus.systemui.qs.base.res.BaseQSResPool", loader);
        if (pool == null) return;
        // The DEX also contains an instance StateFlow getter with the same name and
        // parameters. Select the static int getter explicitly, including its return type.
        for (java.lang.reflect.Method method : pool.getDeclaredMethods()) {
            if (method.getName().equals("getDarkThemeAccentColor") && method.getParameterCount() == 0
                    && method.getReturnType() == int.class
                    && java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                method.setAccessible(true);
                themeAccentColor = method;
                break;
            }
        }
        if (themeAccentColor != null) {
            try {
                XposedHelpers.findAndHookMethod(pool, "updateDarkThemeAccentColor", int.class,
                        new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam p) {
                                if (!p.hasThrowable()) refresh();
                            }
                        });
            } catch (NoSuchMethodError unavailable) {
                log("native QS accent update hook unavailable: " + unavailable);
            }
        }
    }
    private static int activeCircleColor(View tile) {
        if (enabled(tile)) return activeWhite(tile);
        if (android.os.Build.VERSION.SDK_INT >= 37) {
            if (themeAccentColor != null) {
                try { return (Integer) themeAccentColor.invoke(null); }
                catch (ReflectiveOperationException ignored) { /* Resolve the live theme below. */ }
            }
            TypedValue accent = new TypedValue();
            if (tile.getContext().getTheme().resolveAttribute(android.R.attr.colorAccent, accent, true))
                return accent.resourceId != 0 ? tile.getContext().getColor(accent.resourceId) : accent.data;
        }
        return Color.WHITE;
    }
    private static View.OnClickListener routedClick(View tile, Card card,
            View.OnClickListener primary, View.OnClickListener secondary) {
        return view -> {
            if (circleEnabled(tile) && !card.circleClick && secondary != null) secondary.onClick(view);
            else if (primary != null) primary.onClick(view);
            card.circleClick = false;
        };
    }

    private static ColorStateList tintForIcon(View icon) {
        if (!enabled(icon)) return tint(Color.WHITE);
        View tile = tileOwner(icon);
        Object state = tile == null ? null : XposedHelpers.getObjectField(tile, "mTempState");
        int active = state == null ? (Integer) XposedHelpers.getStaticObjectField(tileState, "DEFAULT_ICON_COLOR")
                : XposedHelpers.getIntField(state, "colorfulConfig");
        return tint(active);
    }
    private static ColorStateList tint(int active) {
        return tints.computeIfAbsent(active, color -> (ColorStateList) XposedHelpers.callMethod(
                XposedHelpers.newInstance(iconColorState, color, Color.WHITE, 0x66ffffff, true),
                "getColorStateList", color));
    }
    private static void setTint(Object proxy, ColorStateList tint) {
        boolean previous = settingTint; settingTint = true;
        try { XposedHelpers.callMethod(proxy, "setTintList", tint); }
        finally { settingTint = previous; }
    }
    static void updateLegacyCard(View tile) {
        bind(tile);
        updateCard(tile);
    }

    static void onLegacyTouch(View tile, MotionEvent event) {
        Card card = cards.get(tile);
        if (card == null || !circleEnabled(tile)) return;
        if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) { card.circleClick = false; return; }
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return;
        View circle = card.circle == null ? null : card.circle.get();
        if (circle == null || !(circle.getParent() instanceof View frame)) { card.circleClick = false; return; }
        float dx = event.getX() - frame.getX() - circle.getX() - circle.getWidth() / 2f;
        float dy = event.getY() - frame.getY() - circle.getY() - circle.getHeight() / 2f;
        float radius = circle.getWidth() / 2f;
        card.circleClick = dx * dx + dy * dy <= radius * radius;
    }

    private static void bind(View tile) {
        if (cards.containsKey(tile)) return;
        Card card = new Card();
        cards.put(tile, card);
        tile.addOnLayoutChangeListener(card.listener);

        View indicator = (View) XposedHelpers.getObjectField(tile, "mIndicatorContainer");
        View.OnClickListener primary = clickListener(tile);
        View.OnClickListener secondary = indicator == null ? null : clickListener(indicator);
        if (primary != null && secondary != null) {
            card.primary = new WeakReference<>(primary);
            card.secondary = new WeakReference<>(secondary);
            tile.setOnClickListener(routedClick(tile, card, primary, secondary));
        }
    }
    private static View.OnClickListener clickListener(View view) {
        Object listeners = XposedHelpers.getObjectField(view, "mListenerInfo");
        return listeners == null ? null
                : (View.OnClickListener) XposedHelpers.getObjectField(listeners, "mOnClickListener");
    }
    private static void updateCard(View tile) {
        Card card = cards.get(tile);
        if (card == null) return;
        ViewGroup frame = (ViewGroup) XposedHelpers.getObjectField(tile, "mIconFrame");
        View circle = card.circle == null ? null : card.circle.get();
        View icon = (View) XposedHelpers.callMethod(tile, "getIcon");
        View label = (View) XposedHelpers.getObjectField(tile, "mLabelContainer");
        View indicator = (View) XposedHelpers.getObjectField(tile, "mIndicatorContainer");
        View arrow = (View) XposedHelpers.getObjectField(tile, "mExpandIndicator");
        if (card.nativeTranslationX == null) card.nativeTranslationX = icon.getTranslationX();
        if (card.indicatorVisibility == null && indicator != null) card.indicatorVisibility = indicator.getVisibility();
        float scale = MergedCardRatioHooks.ratioEnabled(tile) ? MergedCardRatioHooks.contentScale(tile) : 1f;
        float unit = tile.getResources().getDisplayMetrics().density * scale;
        updateSubtitle(tile, card, scale);
        ViewGroup.MarginLayoutParams labelParams = label != null && label.getLayoutParams() instanceof ViewGroup.MarginLayoutParams params ? params : null;
        if (!circleEnabled(tile)) {
            if (circle != null) frame.removeView(circle);
            card.circle = null;
            icon.setTranslationX(card.nativeTranslationX);
            if (indicator != null && card.indicatorVisibility != null) indicator.setVisibility(card.indicatorVisibility);
            if (arrow != null) {
                Object state = XposedHelpers.getObjectField(tile, "mTempState");
                if (state != null) arrow.setVisibility(XposedHelpers.getBooleanField(state, "dualTarget") ? View.VISIBLE : View.GONE);
            }
            if (labelParams != null) {
                int start = Math.round(((Number) XposedHelpers.callMethod(tile, "getTitleMarginStart")).floatValue() * scale);
                if (labelParams.getMarginStart() != start || labelParams.getMarginEnd() != 0) {
                    labelParams.setMarginStart(start); labelParams.setMarginEnd(0); label.setLayoutParams(labelParams);
                }
            }
        } else {
            if (circle == null) {
                circle = new View(tile.getContext());
                card.circle = new WeakReference<>(circle);
                circle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                card.shape = new GradientDrawable(); card.shape.setShape(GradientDrawable.OVAL);
                circle.setBackground(card.shape);
                frame.addView(circle, Math.min(1, frame.getChildCount()), new FrameLayout.LayoutParams(1, 1));
            }
            int state = XposedHelpers.getIntField(tile, "mTileIconState");
            card.shape.setColor(state == 2 ? activeCircleColor(tile) : 0x1affffff);

            int size = Math.max(1, Math.round(38f * unit));
            Drawable leafBackground = backgroundLeaf(tile);
            boolean mix = leafBackground != null && leafBackground.getClass().getSimpleName().equals("MixColorTileDrawable");
            Drawable fill = card.shape;
            if (state == 2 && mix && enabled(tile) && activeBlurAvailable) {
                try {
                    boolean night = tile.getResources().getConfiguration().isNightModeActive();
                    Drawable activeShape = card.activeShape == null ? null : card.activeShape.get();
                    if (activeShape == null || card.activeNight != night || (activeBlurModern7Arg && card.activeSize != size)) {
                        Object manager = XposedHelpers.getStaticObjectField(seekBarBlurManager, "INSTANCE");
                        if (activeBlurModern7Arg) {
                            activeShape = (Drawable) XposedHelpers.callMethod(manager, "getSeekBarActiveDrawable",
                                    circle, new android.graphics.Rect(0, 0, size, size),
                                    size / 2f, 0f, false, false, 1f);
                            card.activeSize = size;
                        } else {
                            activeShape = (Drawable) XposedHelpers.callMethod(manager, "getSeekBarActiveDrawable", circle);
                            card.activeSize = 0;
                        }
                        card.activeShape = new WeakReference<>(activeShape);
                        card.activeNight = night;
                    }
                    if (!activeBlurModern7Arg && card.activeSize != size) {
                        Object proxy = XposedHelpers.callMethod(activeShape, "getViewBlurProxy");
                        Object config = XposedHelpers.callMethod(proxy, "getBlurConfig");
                        XposedHelpers.callMethod(config, "setCornerRadius", size / 2f);

                        XposedHelpers.callMethod(config, "setEnableStaticBlurCorner", true);
                        XposedHelpers.callMethod(proxy, "applyBlurConfig");
                        card.activeSize = size;
                    }
                    fill = activeShape;
                } catch (Throwable t) {
                    // 固件更换或移除模糊接口时，保留实色圆形，避免布局回调反复导致 SystemUI 崩溃。
                    activeBlurAvailable = false;
                    card.activeShape = null;
                    log("radiant active blur failed; using solid circle: " + t);
                }
            }
            if (circle.getBackground() != fill) circle.setBackground(fill);
            int inset = Math.round(12f * unit);
            int left = frame.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL
                    ? frame.getWidth() - inset - size : inset;
            int top = (frame.getHeight() - size) / 2;
            if (android.os.Build.VERSION.SDK_INT == 35) {
                FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) circle.getLayoutParams();
                int gravity = Gravity.START | Gravity.CENTER_VERTICAL;
                if (params.width != size || params.height != size || params.gravity != gravity
                        || params.getMarginStart() != inset) {
                    params.width = params.height = size;
                    params.gravity = gravity;
                    params.setMarginStart(inset);
                    circle.setLayoutParams(params);
                }
            }
            circle.layout(left, top, left + size, top + size);
            icon.setTranslationX(left + size / 2f - icon.getLeft() - icon.getWidth() / 2f);
            if (indicator != null && indicator.getVisibility() != View.GONE) indicator.setVisibility(View.GONE);
            if (arrow != null && arrow.getVisibility() != View.GONE) arrow.setVisibility(View.GONE);
            if (labelParams != null) {
                int start = size + inset + Math.round(8f * unit);
                if (labelParams.getMarginStart() != start || labelParams.getMarginEnd() != inset) {
                    labelParams.setMarginStart(start); labelParams.setMarginEnd(inset); label.setLayoutParams(labelParams);
                }
            }
        }
        refreshBackground(tile);
        tile.invalidate();
    }
    private static Drawable backgroundLeaf(View tile) {
        Drawable leaf = android.os.Build.VERSION.SDK_INT == 35
                ? (Drawable) XposedHelpers.callMethod(tile, "getBackgroundDrawable")
                : (Drawable) XposedHelpers.getObjectField(tile, "mBgDrawable");
        while (leaf instanceof DrawableWrapper parent && parent.getDrawable() != null) {
            if (leaf.getClass().getSimpleName().equals("MixColorTileDrawable")
                    || leaf.getClass().getSimpleName().equals("GradientTileDrawable")) break;
            leaf = parent.getDrawable();
        }
        return leaf;
    }
    private static void updateSubtitle(View tile, Card card, float scale) {
        LinearLayout group = (LinearLayout) XposedHelpers.getObjectField(tile, "mLabelGroup");
        TextSwitcher title = (TextSwitcher) XposedHelpers.getObjectField(tile, "mLabel");
        if (group == null || title == null) return;
        TextSwitcher subtitle = card.subtitle == null ? null : card.subtitle.get();
        if (!circleEnabled(tile)) {
            if (subtitle != null) group.removeView(subtitle);
            card.subtitle = null;
            if (card.nativeLabelOrientation != null) group.setOrientation(card.nativeLabelOrientation);
            if (card.nativeTitleHeight != null && title.getLayoutParams().height != card.nativeTitleHeight) {
                ViewGroup.LayoutParams params = title.getLayoutParams();
                params.height = card.nativeTitleHeight; title.setLayoutParams(params);
            }
            return;
        }
        if (subtitle == null) {
            int layoutId = resource(tile, "oplus_separate_highlight_qs_tile_label", "layout");
            ViewGroup nativeLabels = (ViewGroup) LayoutInflater.from(tile.getContext()).inflate(layoutId, group, false);
            subtitle = nativeLabels.findViewById(resource(tile, "tile_label_desc", "id"));
            if (subtitle.getParent() instanceof ViewGroup parent) parent.removeView(subtitle);
            card.nativeLabelOrientation = group.getOrientation();
            card.nativeTitleHeight = title.getLayoutParams().height;
            group.setOrientation(LinearLayout.VERTICAL);
            ViewGroup.LayoutParams params = title.getLayoutParams();
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT; title.setLayoutParams(params);
            group.addView(subtitle, Math.min(1, group.getChildCount()), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            card.subtitle = new WeakReference<>(subtitle);
        }
        Object state = XposedHelpers.getObjectField(tile, "mTempState");
        CharSequence text = "";
        if (state != null && XposedHelpers.getIntField(state, "state") == 2) {
            String spec = (String) XposedHelpers.getObjectField(state, "spec");
            boolean network = "wifi".equals(spec) || "bt".equals(spec);

            CharSequence label = "bt".equals(spec) ? ((TextView) title.getCurrentView()).getText()
                    : (CharSequence) XposedHelpers.getObjectField(state, "label");
            boolean connected = network && !TextUtils.isEmpty(label) && !TextUtils.equals(label,
                    tile.getResources().getString(resource(tile,
                            "wifi".equals(spec) ? "quick_settings_wifi_label" : "quick_settings_bluetooth_label", "string")))
                    && (!"bt".equals(spec) || !TextUtils.equals(label,
                            tile.getResources().getString(resource(tile, "quick_settings_connecting", "string"))));
            text = tile.getResources().getString(resource(tile,
                    connected ? "quick_settings_connected" : "oplus_qs_status_subtitle_open", "string"));
        }
        int visibility = TextUtils.isEmpty(text) ? View.GONE : View.VISIBLE;
        if (subtitle.getVisibility() != visibility) subtitle.setVisibility(visibility);
        TextView current = (TextView) subtitle.getCurrentView();
        if (!TextUtils.equals(current.getText(), text)) subtitle.setCurrentText(text);
        float size = tile.getResources().getDimension(resource(tile, "qs_highlight_tile_text_desc_size", "dimen")) * scale;
        int lineHeightId = resource(tile, "qs_highlight_tile_label_desc_line_height", "dimen");
        int lineHeight = lineHeightId == 0 ? 0 : Math.round(tile.getResources().getDimension(lineHeightId) * scale);
        ColorStateList color = tile.getContext().getColorStateList(resource(tile,
                "status_bar_qs_highlight_tile_label_second_color_active", "color"));
        TextView titleText = (TextView) title.getCurrentView();

        if (subtitle.getPaddingStart() != title.getPaddingStart() || subtitle.getPaddingEnd() != title.getPaddingEnd())
            subtitle.setPaddingRelative(title.getPaddingStart(), subtitle.getPaddingTop(),
                    title.getPaddingEnd(), subtitle.getPaddingBottom());
        LinearLayout.LayoutParams subtitleParams = (LinearLayout.LayoutParams) subtitle.getLayoutParams();
        LinearLayout.LayoutParams titleParams = (LinearLayout.LayoutParams) title.getLayoutParams();

        boolean englishWifi = state != null && "wifi".equals(XposedHelpers.getObjectField(state, "spec"))
                && "en".equals(tile.getResources().getConfiguration().getLocales().get(0).getLanguage());
        int subtitleWidth = englishWifi ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT;
        int subtitleEnd = titleParams.getMarginEnd() - (englishWifi
                ? Math.round(4f * tile.getResources().getDisplayMetrics().density * scale) : 0);
        if (subtitleParams.gravity != Gravity.START
                || subtitleParams.width != subtitleWidth
                || subtitleParams.getMarginStart() != titleParams.getMarginStart()
                || subtitleParams.getMarginEnd() != subtitleEnd) {
            subtitleParams.gravity = Gravity.START;
            subtitleParams.width = subtitleWidth;
            subtitleParams.setMarginStart(titleParams.getMarginStart());
            subtitleParams.setMarginEnd(subtitleEnd);
            subtitle.setLayoutParams(subtitleParams);
        }
        for (int i = 0; i < subtitle.getChildCount(); i++) {
            TextView view = (TextView) subtitle.getChildAt(i);
            view.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            if (view.getPaddingStart() != titleText.getPaddingStart() || view.getPaddingEnd() != titleText.getPaddingEnd())
                view.setPaddingRelative(titleText.getPaddingStart(), view.getPaddingTop(),
                        titleText.getPaddingEnd(), view.getPaddingBottom());
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
            if (params.gravity != (Gravity.START | Gravity.CENTER_VERTICAL)) {
                params.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
                view.setLayoutParams(params);
            }
            if (view.getTextSize() != size) view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
            if (lineHeight > 0 && view.getLineHeight() != lineHeight) view.setLineHeight(lineHeight);
            if (!view.getTextColors().equals(color)) view.setTextColor(color);
        }
        if (titleText.getWidth() > 0 && current.getWidth() > 0) {
            boolean rtl = group.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            float titleStart = title.getX() + titleText.getX() + (rtl
                    ? titleText.getWidth() - titleText.getCompoundPaddingRight() : titleText.getCompoundPaddingLeft());
            float subtitleStart = subtitle.getLeft() + current.getX() + (rtl
                    ? current.getWidth() - current.getCompoundPaddingRight() : current.getCompoundPaddingLeft());
            if (titleText.getLayout() != null && current.getLayout() != null) {
                if (rtl) {
                    titleStart += titleText.getLayout().getLineRight(0)
                            - (titleText.getWidth() - titleText.getCompoundPaddingLeft() - titleText.getCompoundPaddingRight());
                    subtitleStart += current.getLayout().getLineRight(0)
                            - (current.getWidth() - current.getCompoundPaddingLeft() - current.getCompoundPaddingRight());
                } else {
                    titleStart += titleText.getLayout().getLineLeft(0);
                    subtitleStart += current.getLayout().getLineLeft(0);
                }
            }
            // Match the perceived start edge of the smaller description text.
            float offset = titleStart - subtitleStart
                    + (rtl ? 1f : -1f) * tile.getResources().getDisplayMetrics().density * scale;
            if (subtitle.getTranslationX() != offset) subtitle.setTranslationX(offset);
        }
    }
    private static int resource(View tile, String name, String type) {
        return tile.getResources().getIdentifier(name, type, "com.android.systemui");
    }
    private static void refreshBackground(View tile) {
        if (android.os.Build.VERSION.SDK_INT == 35) {
            LegacyMergedHollowHooks.refreshTile(tile);
            return;
        }
        Drawable wrapper = (Drawable) XposedHelpers.getObjectField(tile, "mBgDrawable");
        Drawable leaf = backgroundLeaf(tile);
        if (leaf != null && (leaf.getClass().getSimpleName().equals("MixColorTileDrawable")
                || leaf.getClass().getSimpleName().equals("GradientTileDrawable"))
            ) XposedHelpers.callMethod(leaf, "onStateChange", (Object) wrapper.getState());
    }
    public static void refresh() {
        handler.removeCallbacks(refreshTask);
        handler.post(refreshTask);
    }
    private static void refreshNow() {
            if (android.os.Build.VERSION.SDK_INT == 35) {
                LegacyMergedHollowHooks.refresh();
                LegacyRadiantTrackHooks.refresh();
            }
            for (View icon : new ArrayList<>(volumeIcons.keySet())) if (icon != null) refreshVolumeIcon(icon);
            for (View tile : new ArrayList<>(cards.keySet())) if (tile != null) updateCard(tile);
            for (View icon : new ArrayList<>(icons.keySet())) if (icon != null) {
                Object proxy = icons.get(icon).get();
                if (proxy == null) continue;
                ColorStateList color = enabled(icon) || circleEnabled(icon) ? tintForIcon(icon) : nativeTints.get(proxy);
                setTint(proxy, color); icon.invalidate();
                View tile = tileOwner(icon);
                if (tile != null) { refreshBackground(tile); tile.invalidate(); }
            }
    }
    public static Object captureHotReloadHosts() {
        ArrayList<Object> state = new ArrayList<>();
        state.addAll(volumeIcons.keySet());
        for (View icon : new ArrayList<>(icons.keySet())) if (icon != null) {
            Object proxy = icons.get(icon).get();
            if (proxy != null) state.add(new Object[]{icon, proxy, nativeTints.get(proxy), icon.getRootView()});
        }
        for (View tile : new ArrayList<>(cards.keySet())) if (tile != null) {
            Card card = cards.get(tile);
            state.add(new Object[]{tile, card.primary == null ? null : card.primary.get(),
                    card.secondary == null ? null : card.secondary.get()});
        }
        return state;
    }
    public static void restoreHotReloadHosts(Object state) {
        java.util.HashSet<View> roots = new java.util.HashSet<>();
        if (state instanceof Iterable<?> views) for (Object item : views) {
            if (item instanceof Object[] record && record.length == 4 && record[0] instanceof View icon) {
                icons.put(icon, new WeakReference<>(record[1]));
                nativeTints.put(record[1], (ColorStateList) record[2]);
                if (record[3] instanceof View root) roots.add(root);
            } else if (item instanceof Object[] record && record.length == 3 && record[0] instanceof View tile) {
                bind(tile);
                Card card = cards.get(tile);
                View.OnClickListener primary = (View.OnClickListener) record[1], secondary = (View.OnClickListener) record[2];
                if (primary != null) {
                    card.primary = new WeakReference<>(primary); card.secondary = new WeakReference<>(secondary);
                    tile.setOnClickListener(routedClick(tile, card, primary, secondary));
                }
                roots.add(tile.getRootView());
            } else if (item instanceof View view) {
                // Compatibility with the previous generation's icon-only snapshot.
                roots.add(view.getRootView());
            }
        }
        for (View root : roots) restoreTree(root);
        refreshNow();
    }
    public static void restoreInRoots(Object state) {
        java.util.HashSet<View> roots = new java.util.HashSet<>();
        if (state instanceof Iterable<?> views) for (Object item : views) {
            View view = item instanceof View v ? v
                    : item instanceof Object[] record && record.length > 0 && record[0] instanceof View v ? v : null;
            if (view != null) roots.add(view.getRootView());
        }
        for (View root : roots) restoreTree(root);
        refreshNow();
    }
    private static void restoreTree(View view) {
        if (android.os.Build.VERSION.SDK_INT == 35) {
            if (normalClass != null && normalClass.isInstance(view) && merged(view)) LegacyMergedHollowHooks.track(view);
            if (highlightClass != null && highlightClass.isInstance(view) && merged(view)) bind(view);
            if (view instanceof ViewGroup group)
                for (int i = 0; i < group.getChildCount(); i++) restoreTree(group.getChildAt(i));
            return;
        }
        if (volumeIconClass.isInstance(view) && merged(view)) volumeIcons.put(view, true);
        if (merged(view) && (highlightClass.isInstance(view) || normalClass.isInstance(view))) {
            if (highlightClass.isInstance(view)) bind(view);
            View icon = (View) XposedHelpers.callMethod(view, "getIcon");
            if (!icons.containsKey(icon)) {
                Object proxy = XposedHelpers.getObjectField(icon, "iconViewProxy");
                icons.put(icon, new WeakReference<>(proxy));
                nativeTints.put(proxy, (ColorStateList) XposedHelpers.getObjectField(proxy, "tintList"));
            }
        }
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) restoreTree(group.getChildAt(i));
    }
    public static void cleanupForHotReload() {
        if (android.os.Build.VERSION.SDK_INT == 35) {
            LegacyRadiantTrackHooks.cleanup();
            LegacyMergedHollowHooks.cleanup();
        }
        handler.removeCallbacksAndMessages(null);
        restoring = true;
        try {
            for (View icon : new ArrayList<>(volumeIcons.keySet())) if (icon != null) refreshVolumeIcon(icon);
            for (View tile : new ArrayList<>(cards.keySet())) if (tile != null) {
                Card card = cards.get(tile);
                updateCard(tile); tile.removeOnLayoutChangeListener(card.listener);
                if (card.primary != null) tile.setOnClickListener(card.primary.get());
            }
            for (View icon : new ArrayList<>(icons.keySet())) if (icon != null) {
                View tile = tileOwner(icon);
                if (tile != null) refreshBackground(tile);
            }
            for (Object proxy : new ArrayList<>(nativeTints.keySet())) if (proxy != null) setTint(proxy, nativeTints.get(proxy));
        } finally { cards.clear(); icons.clear(); volumeIcons.clear(); nativeTints.clear(); tints.clear(); restoring = false; }
    }
    private static void deoptimizeVolumeIconCallers(ClassLoader classLoader) {
        deoptimizeMethods(volumeIconClass, "updateIconColor", "disableTheme");
        for (String name : new String[]{
                "com.oplus.systemui.qs.base.seek.OplusQsVolumeIconView$normalRouteIconState$1",
                "com.oplus.systemui.qs.base.seek.OplusQsVolumeIconView$bluetoothRouteIconState$1"}) {
            Class<?> stateClass = XposedHelpers.findClassIfExists(name, classLoader);
            if (stateClass != null) deoptimizeMethods(stateClass, "onVolumeStateChanged");
        }
    }
    private static void deoptimizeMethods(Class<?> clazz, String... names) {
        for (java.lang.reflect.Method method : clazz.getDeclaredMethods()) {
            for (String name : names) {
                if (method.getName().equals(name)) {
                    XposedBridge.deoptimize(method);
                    break;
                }
            }
        }
    }
    private static void refreshVolumeIcon(View icon) {
        Object state = XposedHelpers.getObjectField(icon, "qsVolumeState");
        if (state == null) return;
        int level = (Integer) XposedHelpers.callMethod(state, "getLevel");
        int route = (Integer) XposedHelpers.callMethod(state, "getRoute");
        if (level < 0 || route == -1) return;
        // Same threshold used by native normal, Bluetooth and wired icon states.
        int distance = (Integer) XposedHelpers.callMethod(state, "getDistanceFromBottom");
        syncVolumeRouteConfigs(icon, restoring);
        if (isVolumeLottieActive(icon)) {
            syncVolumeLottieColor(icon, restoring, distance >= 20);
            return;
        }
        XposedHelpers.callMethod(icon, "updateIconColor", level == 0, distance >= 20);
    }
    private static boolean isVolumeLottieActive(View icon) {
        if (!(icon instanceof android.widget.ImageView imageView)) return false;
        Drawable drawable = imageView.getDrawable();
        if (drawable == null) return false;
        return lottieDrawableClass != null
                ? lottieDrawableClass.isInstance(drawable)
                : drawable.getClass().getSimpleName().equals("LottieDrawable");
    }
    private static Object adjustVolumeLottieConfig(View icon, Object config, boolean restore) {
        if (config == null) return null;
        try {
            int blue = (Integer) XposedHelpers.getStaticObjectField(colorfulUtil, "QS_COLORFUL_ICON_ACTIVE_BLUE_COLOR");
            int gray = (Integer) XposedHelpers.getStaticObjectField(colorUtil, "BRIGHTNESS_ICON_BG_LIGHT_COLOR");
            int mute = (Integer) XposedHelpers.callMethod(icon, "getMuteIconColor");
            int start = XposedHelpers.getIntField(config, "startColor");
            int end = XposedHelpers.getIntField(config, "endColor");
            float startAlpha = XposedHelpers.getFloatField(config, "startAlpha");
            float endAlpha = XposedHelpers.getFloatField(config, "endAlpha");
            int nextStart = start, nextEnd = end;
            float nextStartAlpha = startAlpha, nextEndAlpha = endAlpha;
            if (restore) {
                if (start == gray || (start != 0 && start != mute && start != blue)) {
                    nextStart = blue;
                    if (Float.compare(startAlpha, VOLUME_UNMUTE_GRAY_ALPHA) == 0) nextStartAlpha = 1f;
                }
                if (end == gray || (end != 0 && end != mute && end != blue)) {
                    nextEnd = blue;
                    if (Float.compare(endAlpha, VOLUME_UNMUTE_GRAY_ALPHA) == 0) nextEndAlpha = 1f;
                }
            } else {
                if (start != 0 && start != mute) {
                    nextStart = gray;
                    if (startAlpha > VOLUME_UNMUTE_GRAY_ALPHA) nextStartAlpha = VOLUME_UNMUTE_GRAY_ALPHA;
                }
                if (end != 0 && end != mute) {
                    nextEnd = gray;
                    if (endAlpha > VOLUME_UNMUTE_GRAY_ALPHA) nextEndAlpha = VOLUME_UNMUTE_GRAY_ALPHA;
                }
            }
            if (nextStart == start && nextEnd == end
                    && Float.compare(nextStartAlpha, startAlpha) == 0
                    && Float.compare(nextEndAlpha, endAlpha) == 0) return null;
            return XposedHelpers.newInstance(config.getClass(), nextStartAlpha, nextEndAlpha, nextStart, nextEnd);
        } catch (Throwable ignored) { return null; }
    }
    private static void syncVolumeRouteConfigs(View icon, boolean restore) {
        for (String field : new String[]{"normalRouteIconState", "bluetoothRouteIconState"}) {
            try {
                Object routeState = XposedHelpers.getObjectField(icon, field);
                if (routeState == null) continue;
                Object config = XposedHelpers.getObjectField(routeState, "colorfulConfig");
                Object replacement = adjustVolumeLottieConfig(icon, config, restore);
                if (replacement != null) XposedHelpers.setObjectField(routeState, "colorfulConfig", replacement);
            } catch (Throwable ignored) {}
        }
    }
    private static void syncVolumeLottieColor(View icon, boolean restore, boolean aboveThreshold) {
        try {
            Object config = XposedHelpers.getObjectField(icon, "colorfulConfig");
            Object replacement = adjustVolumeLottieConfig(icon, config, restore);
            if (replacement != null) {
                String asset = (String) XposedHelpers.getObjectField(icon, "assetFileName");
                XposedHelpers.callMethod(icon, "setTintColorfulConfig", asset != null ? asset : "", replacement);
                config = replacement;
            }
            if (config != null) {
                float targetAlpha = XposedHelpers.getFloatField(config, "endAlpha");
                if (aboveThreshold && !restore && targetAlpha > VOLUME_UNMUTE_GRAY_ALPHA)
                    targetAlpha = VOLUME_UNMUTE_GRAY_ALPHA;
                icon.setAlpha(targetAlpha);
            } else if (aboveThreshold) {
                icon.setAlpha(restore ? 1f : VOLUME_UNMUTE_GRAY_ALPHA);
            }
            icon.invalidate();
        } catch (Throwable ignored) {}
    }
    private static final class Card {
        WeakReference<View> circle;
        GradientDrawable shape;
        WeakReference<Drawable> activeShape;
        int activeSize;
        boolean activeNight;
        Float nativeTranslationX;
        Integer indicatorVisibility;
        boolean circleClick;
        WeakReference<TextSwitcher> subtitle;
        Integer nativeTitleHeight, nativeLabelOrientation;
        WeakReference<View.OnClickListener> primary, secondary;
        final View.OnLayoutChangeListener listener = (view, l, t, r, b, ol, ot, or, ob) -> updateCard(view);
    }
}
