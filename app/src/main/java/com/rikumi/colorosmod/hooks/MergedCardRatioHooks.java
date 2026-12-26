package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.util.TypedValue;

import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import com.rikumi.colorosmod.xposed.XposedBridge;

import java.util.ArrayList;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

public final class MergedCardRatioHooks {
    private static Class<?> containerClass, constraintParamsClass, highlightClass, mediaClass, roundRectClass, iconClass, normalTileClass;
    private static Class<?> mediaBackdropClass;
    private static float lastMediaRadiusDiagnostic = Float.NaN;
    private static final WeakHashMap<View, Boolean> mediaHosts = new WeakHashMap<>();
    private static final WeakHashMap<View, WeakReference<View>> mediaUnitCards = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, Boolean> hosts = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, MediaTilePlacement> mediaTilePlacements = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> nativeLabelPadding = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> layoutListeners = new WeakHashMap<>();
    private static final View.OnLayoutChangeListener layoutListener = (view, l, t, r, b, ol, ot, or, ob) -> {
        if (!ratioEnabled(view)) {
            if (mediaClass != null && mediaClass.isInstance(view) && customHighlightRadius(view) != null) applyOutline(view);
            return;
        }
        if (containerClass.isInstance(view)) refreshPaths((ViewGroup) view);
        else adjustLayout(view);
    };
    private static final WeakHashMap<ViewGroup, Float> cardScales = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, WeakReference<ViewGroup>> gridCards = new WeakHashMap<>();
    private static final WeakHashMap<View, Original> originals = new WeakHashMap<>();
    private static final WeakHashMap<View, IconTransform> iconTransforms = new WeakHashMap<>();
    private static final WeakHashMap<View, Integer> iconSizes = new WeakHashMap<>();
    private static final java.util.Map<Class<?>, String> iconSizeFields = new WeakHashMap<>();
    private static final WeakHashMap<View, Geometry> geometry = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, GeometryPass> geometryPasses = new WeakHashMap<>();
    private static final WeakHashMap<View, RadiusState> radii = new WeakHashMap<>();
    private static final WeakHashMap<View, Float> sliderRadii = new WeakHashMap<>();
    private static final ThreadLocal<View> outlineOwner = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> restoringRadius = new ThreadLocal<>();
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final ThreadLocal<Boolean> remeasuring = new ThreadLocal<>();
    static boolean ratioEnabled(View view) {
        return MergedSplitShadeHooks.phoneLayout(view) || (readBool(KEY_QS_MERGED_CARD_RATIO, false)
                && (view.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT
                    || MergedLandscapeHooks.enabled(view)));
    }

    private static float iconFactor(View view) {
        if (!ratioEnabled(view)) return 1f;
        if (MergedTileGridHooks.root(view) != null)
            return readBool(KEY_QS_MERGED_FOUR_COLUMNS, false) ? 1f : .92f;
        return .95f;
    }

    static float gapFraction(View view) {
        boolean tablet = view.getResources().getConfiguration().smallestScreenWidthDp >= 600;
        int value = readBool(KEY_QS_MERGED_GAP_ENABLED, false)
                ? readInt(KEY_QS_MERGED_GAP_PERCENT_TENTHS, 50) : 50;
        return MergedLandscapeGeometry.columnGapFraction(value, tablet,
                MergedSplitShadeHooks.enabled(view.getResources()));
    }

    private static int contentWidth(View cards) {
        return Math.max(0, cards.getMeasuredWidth() - cards.getPaddingLeft() - cards.getPaddingRight());
    }

    static Float regionGap(View panel) {
        if (containerClass == null) return null;
        int containerId = NotificationResourceIds.get(panel.getResources(), "quick_settings_container", "id", "com.android.systemui");
        int cardsId = NotificationResourceIds.get(panel.getResources(), "oplus_qs_tile_media_container", "id", "com.android.systemui");
        if (containerId == 0 || cardsId == 0) return null;
        for (View ancestor = panel; ancestor != null;
                ancestor = ancestor.getParent() instanceof View parent ? parent : null) {
            if (ancestor.getId() != containerId) continue;
            View cards = ancestor.findViewById(cardsId);
            if (cards == null || !containerClass.isInstance(cards)) return null;
            int width = contentWidth(cards);
            return width > 0 ? (float) Math.round(width * gapFraction(cards)) : null;
        }
        return null;
    }

    public static void hook(XC_LoadPackage.LoadPackageParam pkg) {
        try {
            containerClass = XposedHelpers.findClass("com.oplus.systemui.qs.OplusQSTileMediaContainer", pkg.classLoader);
            constraintParamsClass = XposedHelpers.findClass("androidx.constraintlayout.widget.ConstraintLayout$LayoutParams", pkg.classLoader);
            hookMediaTilesOnTop(pkg);
            highlightClass = XposedHelpers.findClass("com.oplus.systemui.qs.base.tile.OplusQSHighlightTileView", pkg.classLoader);
            MergedSplitShadeHooks.hook(pkg);
            MergedTileGridHooks.hook(pkg);
            MergedLandscapeHooks.hook(pkg);
            normalTileClass = XposedHelpers.findClass("com.oplus.systemui.qs.base.tile.OplusQSTileBaseView", pkg.classLoader);
            iconClass = XposedHelpers.findClass("com.android.systemui.plugins.qs.QSIconView", pkg.classLoader);
            mediaClass = XposedHelpers.findClassIfExists("com.oplus.systemui.qs.media.OplusQsBaseMediaPanelView", pkg.classLoader);
            if (mediaClass == null)
                mediaClass = XposedHelpers.findClass("com.oplus.systemui.qs.media.OplusQsMediaPanelView", pkg.classLoader);
            mediaBackdropClass = XposedHelpers.findClassIfExists("com.oplus.systemui.qs.media.multilight.OplusQsMediaBackgroundDrawable", pkg.classLoader);
            NotificationLayoutCompat.optionalHook(mediaClass, "getContainerCornerRadius", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Float radius = customHighlightRadius((View) p.thisObject);
                    if (radius != null) p.setResult(radius);
                }
            });
            roundRectClass = XposedHelpers.findClassIfExists("com.oplusos.systemui.common.outline.RoundRectOutlineProvider", pkg.classLoader);
            XC_MethodHook iconMeasure = new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            View icon = (View) p.thisObject;
                            if (!ratioEnabled(icon) || mergedRoot(icon) == null) return;
                            int size = updateIconSize(icon);

                            p.args[0] = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY);
                            p.args[1] = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY);
                            if (icon.getParent() instanceof View frame && frame.getParent() instanceof View tile
                                    && highlightClass.isInstance(tile)) {
                                // 图形本身放大，仍在原来的宽容器内居中，避免挤到卡片左边缘。
                                int nativeWidth = XposedHelpers.getIntField(tile, "mIconSize");
                                int width = Math.max(size, Math.round(nativeWidth * areaScale(icon)));
                                p.args[0] = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
                            }
                        }
                    };
            try {
                XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.tileimpl.OplusQSIconViewImpl", pkg.classLoader,
                        "onMeasure", int.class, int.class, iconMeasure);
            } catch (Throwable inheritedOnMeasure) {
                XposedHelpers.findAndHookDeclaredMethod("com.android.systemui.qs.tileimpl.QSIconViewImpl", pkg.classLoader,
                        "onMeasure", int.class, int.class, iconMeasure);
            }
            Class<?> concreteIcon = XposedHelpers.findClassIfExists(
                    "com.oplus.systemui.qs.tileimpl.OplusQSIconViewImpl", pkg.classLoader);
            if (concreteIcon == null) concreteIcon = XposedHelpers.findClass(
                    "com.android.systemui.qs.tileimpl.QSIconViewImpl", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod(concreteIcon, "onConfigurationChanged", Configuration.class,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            View icon = (View) p.thisObject;
                            // 原生回调刚写入本次配置的基准像素值；关闭功能时应恢复这个值。
                            if (iconSizes.containsKey(icon)) iconSizes.put(icon, nativeIconSize(icon));
                            if (!ratioEnabled(icon) || mergedRoot(icon) == null) return;
                            updateIconSize(icon);
                            icon.requestLayout();
                        }
                    });
            XposedHelpers.findAndHookMethod(concreteIcon, "onLayout", boolean.class, int.class, int.class,
                    int.class, int.class, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            View icon = (View) p.thisObject;
                            if (ratioEnabled(icon) && mergedRoot(icon) != null) normalizeIconScale(icon);
                        }
                    });
            XC_MethodHook nativeTileResources = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    View tile = (View) p.thisObject;
                    ViewGroup root = mergedRoot(tile);
                    if (root == null) return;
                    View icon = (View) XposedHelpers.callMethod(tile, "getIcon");
                    // 记录原生刚更新的缩放，关闭功能或切到横屏时恢复当前配置。
                    if (icon != null && iconTransforms.containsKey(icon))
                        iconTransforms.put(icon, new IconTransform(icon));
                    if (!ratioEnabled(tile)) return;

                    geometryPasses.remove(root);
                    if (containerClass.isInstance(root)) cardScales.remove(root);
                    if (icon != null) {
                        updateIconSize(icon);
                        icon.requestLayout();
                    }
                    root.requestLayout();
                }
            };
            XposedHelpers.findAndHookDeclaredMethod(normalTileClass, "updateIconResource", nativeTileResources);
            XposedHelpers.findAndHookDeclaredMethod(highlightClass, "onConfigurationChanged", Configuration.class,
                    nativeTileResources);
            XC_MethodHook labelPadding = new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            View tile = (View) p.thisObject;
                            if (!ratioEnabled(tile) || MergedTileGridHooks.root(tile) == null) return;
                            View group = field(tile, "mLabelGroup"), indicator = field(tile, "mExpandIndicator");
                            if (group != null) {
                                nativeLabelPadding.put(group, true);
                                int padding = indicator != null && indicator.getVisibility() == View.VISIBLE
                                        ? Math.round(XposedHelpers.getIntField(tile, "mTileLabelMargin") * areaScale(tile)) : 0;
                                if (group.getPaddingLeft() != padding || group.getPaddingRight() != padding
                                        || group.getPaddingTop() != 0 || group.getPaddingBottom() != 0)
                                    group.setPadding(padding, 0, padding, 0);
                            }
                            p.setResult(null);
                        }
                    };
            try {
                XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.tileimpl.OplusQSTileViewImpl", pkg.classLoader,
                        "updateLabelPadding", labelPadding);
            } catch (Throwable oldLabelMethod) {
                XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.tileimpl.OplusQSTileViewImpl", pkg.classLoader,
                        "updateLabelPadding$1", labelPadding);
            }
            if (roundRectClass != null) {
            Class<?> cornerProvider = XposedHelpers.findClassIfExists("com.oplusos.systemui.common.outline.CornerOutlineProvider", pkg.classLoader);
            if (cornerProvider != null) {
            XC_MethodHook installOutline = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    View owner = outlineOwner.get();
                    if (owner == null) return;
                    Object drawable = XposedHelpers.getObjectField(owner,
                            (highlightClass.isInstance(owner) || normalTileClass.isInstance(owner)) ? "mBgDrawable" : "transitionDrawable");
                    if (drawable != p.thisObject) return;
                    Object source = nativeOutlineSource(owner, p.args[0]);
                    RadiusState state = radii.get(owner);
                    if (state != null && state.drawable.get() == drawable && source == state.installed) return;
                    if (source == null || !roundRectClass.isInstance(source)) return;
                    Object resolved = outlineProvider(owner, source);
                    float scaled = ((Number) XposedHelpers.callMethod(resolved, "getCornerRadius")).floatValue();
                    Object provider;
                    if (state != null && state.drawable.get() == drawable && source == state.source && state.radius == scaled) {
                        provider = state.installed;
                    } else {
                        provider = resolved;
                        radii.put(owner, new RadiusState(drawable, source, provider, scaled));
                    }
                    // 原生路径更新直接消费最终半径，不先应用原始路径再更新一次模糊配置。
                    p.args[0] = provider;
                }
            };
            XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.base.res.drawable.TileDrawableWrapper", pkg.classLoader,
                    "setPathProvider", cornerProvider, installOutline);
            XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.base.res.drawable.TileLayerDrawable", pkg.classLoader,
                    "setPathProvider", cornerProvider, installOutline);
            XC_MethodHook outlineChanged = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    p.setObjectExtra("previousOutlineOwner", outlineOwner.get());
                    View view = (View) p.thisObject;
                    if (mediaClass.isInstance(view)) { mediaHosts.put(view, true); ensureLayoutListener(view); }
                    if ((mergedRoot(view) != null && ratioEnabled(view)) || customHighlightRadius(view) != null) outlineOwner.set(view);
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    View previous = (View) p.getObjectExtra("previousOutlineOwner");
                    if (previous != null) outlineOwner.set(previous); else outlineOwner.remove();
                    View view = (View) p.thisObject;
                    if (!p.hasThrowable() && ((mergedRoot(view) != null && ratioEnabled(view))
                            || customHighlightRadius(view) != null)) applyOutline(view);
                }
            };
            XposedHelpers.findAndHookDeclaredMethod(highlightClass, "onOutlineUpdate", java.util.List.class, outlineChanged);
            XposedHelpers.findAndHookDeclaredMethod(mediaClass, "onOutlineUpdate", outlineChanged);
            XposedHelpers.findAndHookDeclaredMethod(normalTileClass, "onOutlineUpdate", java.util.List.class, outlineChanged);
            }
            }
            XposedHelpers.findAndHookDeclaredMethod(containerClass, "onFinishInflate", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    hosts.put((ViewGroup) p.thisObject, true);
                }
            });
            XC_MethodHook containerResources = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    restoreMediaTiles((ViewGroup) p.thisObject);
                    restore((ViewGroup) p.thisObject);
                    MergedPhoneCardLayout.restore((ViewGroup) p.thisObject);
                }
            };
            for (java.lang.reflect.Method method : containerClass.getDeclaredMethods()) {
                if (method.getName().startsWith("updateResources") && method.getParameterCount() == 0
                        && method.getReturnType() == void.class)
                    XposedBridge.hookMethod(method, containerResources);
            }
            Class<?> layout = XposedHelpers.findClass("androidx.constraintlayout.widget.ConstraintLayout", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod(layout, "onMeasure", int.class, int.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (containerClass.isInstance(p.thisObject) && !ratioEnabled((View) p.thisObject))
                        restore((ViewGroup) p.thisObject);
                    if (containerClass.isInstance(p.thisObject)) {
                        int spec = (Integer) p.args[0];
                        int width = View.MeasureSpec.getMode(spec) == View.MeasureSpec.UNSPECIFIED
                                ? ((View) p.thisObject).getMeasuredWidth() : View.MeasureSpec.getSize(spec);
                        MergedPhoneCardLayout.update((ViewGroup) p.thisObject, width);
                    }
                    if (!enabled(p)) return;
                    ViewGroup root = (ViewGroup) p.thisObject;
                    hosts.put(root, true);
                    ensureLayoutListener(root);
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!enabled(p) || p.hasThrowable()) return;
                    ViewGroup root = (ViewGroup) p.thisObject;
                    int width = contentWidth(root);
                    if (width <= 0) return;
                    int gap = Math.round(width * gapFraction(root));
                    boolean marginsChanged = false;
                    for (int i = 0; i < root.getChildCount(); i++)
                        marginsChanged |= margins(root.getChildAt(i), gap);
                    ViewGroup sliderContainer = (ViewGroup) field(root, "mQsSeekBarContainer");
                    if (sliderContainer != null) for (int i = 0; i < sliderContainer.getChildCount(); i++)
                        marginsChanged |= margins(sliderContainer.getChildAt(i), gap);
                    if (marginsChanged) remeasure(root, p);
                    boolean changed = highlight((ViewGroup) field(root, "mFirstTileContainer"), gap);
                    changed |= highlight((ViewGroup) field(root, "mSecondTileContainer"), gap);
                    View media = field(root, "mQsMediaPanelContainer");
                    if (media != null && media.getVisibility() != View.GONE && media.getMeasuredWidth() > 0)
                        changed |= height(media, media.getMeasuredWidth());
                    ViewGroup sliders = (ViewGroup) field(root, "mQsSeekBarContainer");
                    if (sliders != null && sliders.getVisibility() != View.GONE) {
                        int maxHeight = 0;
                        for (int i = 0; i < sliders.getChildCount(); i++) {
                            View slider = sliders.getChildAt(i);
                            if (slider.getVisibility() == View.GONE || slider.getMeasuredWidth() <= 0) continue;
                            int h = slider.getMeasuredWidth() * 2 + gap;
                            changed |= height(slider, h);
                            ViewGroup.LayoutParams lp = slider.getLayoutParams();
                            if (XposedHelpers.getIntField(lp, "topToTop") != 0) {
                                XposedHelpers.setIntField(lp, "topToTop", 0);
                                slider.setLayoutParams(lp);
                                changed = true;
                            }
                            maxHeight = Math.max(maxHeight, h);
                        }
                        if (maxHeight > 0) changed |= height(sliders, maxHeight + sliders.getPaddingTop() + sliders.getPaddingBottom());
                    }
                    float scale = calculateCardScale(root);
                    Float previousScale = cardScales.put(root, scale);
                    if (previousScale == null || Math.abs(previousScale - scale) > 1e-4f)
                        MergedTileGridHooks.onCardScaleChanged(root);
                    changed |= applyGeometryIfNeeded(root);
                    if (changed) remeasure(root, p);
                }
            });
        } catch (Throwable t) { log("merged card ratio hook failed: " + t); }
    }

    private static void hookMediaTilesOnTop(XC_LoadPackage.LoadPackageParam pkg) {
        try {
            Class<?> layout = XposedHelpers.findClass("androidx.constraintlayout.widget.ConstraintLayout", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod(layout, "onLayout", boolean.class,
                    int.class, int.class, int.class, int.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (containerClass.isInstance(p.thisObject)) restoreMediaTiles((ViewGroup) p.thisObject);
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || !containerClass.isInstance(p.thisObject)) return;
                    ViewGroup root = (ViewGroup) p.thisObject;
                    hosts.put(root, true);
                    if (!mediaTilesOnTop(root)) return;
                    View first = field(root, "mFirstTileContainer"), second = field(root, "mSecondTileContainer");
                    View media = field(root, "mQsMediaPanelContainer"), sliders = field(root, "mQsSeekBarContainer");
                    if (!visibleCard(root, first) || !visibleCard(root, second)
                            || !visibleCard(root, media) || !visibleCard(root, sliders)) return;
                    if (first.getTop() != second.getTop() || media.getTop() != sliders.getTop()
                            || !(first.getRight() <= second.getLeft() || second.getRight() <= first.getLeft())) return;
                    int rowTop = first.getTop(), rowBottom = Math.max(first.getBottom(), second.getBottom());
                    int controlsBottom = Math.max(media.getBottom(), sliders.getBottom());
                    if (rowTop < controlsBottom) return;
                    // 交换真实布局位置，保留测量高度、横向约束与原生/自定义行间距。
                    MediaTilePlacement placement = new MediaTilePlacement(first, second, media, sliders,
                            media.getTop() - rowTop, rowBottom - controlsBottom);
                    mediaTilePlacements.put(root, placement);
                    placement.applyTranslations();
                }
            });
            Class<?> function = XposedHelpers.findClass("kotlin.jvm.functions.Function1", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod(containerClass, "updateSubTranslationY",
                    float.class, int.class, function, boolean.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    MediaTilePlacement placement = mediaTilePlacements.get((ViewGroup) p.thisObject);
                    if (placement != null) placement.restoreTranslations();
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    ViewGroup root = (ViewGroup) p.thisObject;
                    MediaTilePlacement placement = mediaTilePlacements.get(root);
                    if (placement == null) return;
                    if (p.hasThrowable() || !mediaTilesOnTop(root)) restoreMediaTiles(root);
                    else placement.applyTranslations();
                }
            });
        } catch (Throwable t) { log("merged media tiles on top hook failed: " + t); }
    }

    private static boolean mediaTilesOnTop(View root) {
        return readBool(KEY_QS_MERGED_MEDIA_TILES_ON_TOP, false)
                && (MergedSplitShadeHooks.phoneLayout(root)
                    || (root.getResources().getConfiguration().smallestScreenWidthDp < 600
                        && !XposedHelpers.getBooleanField(root, "isLargeFoldWithOpened")))
                && Boolean.TRUE.equals(XposedHelpers.callMethod(root, "getMediaMode"));
    }

    private static boolean visibleCard(ViewGroup root, View view) {
        return view != null && view.getParent() == root && view.getVisibility() == View.VISIBLE
                && view.getWidth() > 0 && view.getHeight() > 0;
    }

    private static void restoreMediaTiles(ViewGroup root) {
        MediaTilePlacement placement = mediaTilePlacements.remove(root);
        if (placement != null) placement.restore();
    }

    private static final class MediaTilePlacement {
        final ArrayList<WeakReference<View>> views = new ArrayList<>(4);
        final int[] originalTop = new int[4], appliedTop = new int[4];
        final float[] originalTranslation = new float[4], appliedTranslation = new float[4];
        boolean translated;

        MediaTilePlacement(View first, View second, View media, View sliders, int tileOffset, int controlsOffset) {
            for (View view : new View[]{first, second, media, sliders}) {
                int i = views.size();
                views.add(new WeakReference<>(view));
                originalTop[i] = view.getTop();
                view.offsetTopAndBottom(i < 2 ? tileOffset : controlsOffset);
                appliedTop[i] = view.getTop();
            }
        }

        void applyTranslations() {
            restoreTranslations();
            View first = views.get(0).get();
            if (first == null) return;
            float lowerFloor = first.getTranslationY();
            for (int i = 0; i < views.size(); i++) {
                View view = views.get(i).get();
                if (view == null) continue;
                originalTranslation[i] = view.getTranslationY();
                // 第二层的展开位移随播控和滑条下移，顶行磁贴改用第一层位移。
                appliedTranslation[i] = i < 2 ? 0f : originalTranslation[i] + lowerFloor;
                view.setTranslationY(appliedTranslation[i]);
            }
            translated = true;
        }

        void restoreTranslations() {
            if (!translated) return;
            for (int i = 0; i < views.size(); i++) {
                View view = views.get(i).get();
                if (view != null && view.getTranslationY() == appliedTranslation[i])
                    view.setTranslationY(originalTranslation[i]);
            }
            translated = false;
        }

        void restore() {
            restoreTranslations();
            for (int i = 0; i < views.size(); i++) {
                View view = views.get(i).get();
                if (view != null && view.getTop() == appliedTop[i])
                    view.offsetTopAndBottom(originalTop[i] - appliedTop[i]);
            }
        }
    }

    private static void remeasure(ViewGroup root, XC_MethodHook.MethodHookParam p) {
        remeasuring.set(true);
        try {
            XposedHelpers.callMethod(root, "onMeasure", new Class<?>[]{int.class, int.class}, p.args[0], p.args[1]);
        } finally { remeasuring.remove(); }
    }

    private static View field(Object host, String name) {
        return (View) XposedHelpers.getObjectField(host, name);
    }

    private static void remember(View view) {
        if (!originals.containsKey(view)) originals.put(view, new Original(view));
    }

    private static boolean enabled(XC_MethodHook.MethodHookParam p) {
        return !Boolean.TRUE.equals(remeasuring.get()) && containerClass.isInstance(p.thisObject)
                && ratioEnabled((View) p.thisObject);
    }

    private static boolean highlight(ViewGroup holder, int gap) {
        if (holder == null || holder.getVisibility() == View.GONE || holder.getMeasuredWidth() <= 0) return false;
        boolean changed = height(holder, Math.max(1, Math.round((holder.getMeasuredWidth() - gap) / 2f)));
        for (int i = 0; i < holder.getChildCount(); i++) {
            View tile = holder.getChildAt(i);
            if (!highlightClass.isInstance(tile)) continue;
            changed |= height(tile, ViewGroup.LayoutParams.MATCH_PARENT);
            changed |= height(field(tile, "mIconFrame"), ViewGroup.LayoutParams.MATCH_PARENT);
        }
        return changed;
    }

    private static boolean height(View view, int height) {
        remember(view);
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        boolean changed = lp.height != height;
        if (constraintParamsClass.isInstance(lp) && XposedHelpers.getObjectField(lp, "dimensionRatio") != null) {
            XposedHelpers.setObjectField(lp, "dimensionRatio", null);
            changed = true;
        }
        if (changed) {
            lp.height = height;
            view.setLayoutParams(lp);
        }
        return changed;
    }

    private static boolean margins(View view, int gap) {
        if (!(view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp)
                || MergedPhoneCardLayout.manages(view)) return false;
        remember(view);
        Original original = originals.get(view);
        int startGap = gap, endGap = gap;
        if (constraintParamsClass.isInstance(lp) && containerClass.isInstance(view.getParent())) {
            int guide = NotificationResourceIds.get(view.getResources(), "guide_line", "id", "com.android.systemui");
            // 共享中线两侧各承担半个间距；直接连接相邻卡片的单边约束保留完整间距。
            if (guide != 0) {
                if (XposedHelpers.getIntField(lp, "startToStart") == guide
                        || XposedHelpers.getIntField(lp, "startToEnd") == guide)
                    startGap = gap - gap / 2;
                if (XposedHelpers.getIntField(lp, "endToStart") == guide
                        || XposedHelpers.getIntField(lp, "endToEnd") == guide)
                    endGap = gap / 2;
            }
        }
        int start = original.start > 0 ? startGap : original.start;
        int end = original.end > 0 ? endGap : original.end;
        int top = original.top > 0 ? gap : original.top;
        int bottom = original.bottom > 0 ? gap : original.bottom;
        if (lp.getMarginStart() != start || lp.getMarginEnd() != end || lp.topMargin != top || lp.bottomMargin != bottom) {
            lp.setMarginStart(start); lp.setMarginEnd(end); lp.topMargin = top; lp.bottomMargin = bottom;
            view.setLayoutParams(lp);
            return true;
        }
        return false;
    }

    private static ViewGroup mergedRoot(View view) {
        View ancestor = view;
        while (ancestor != null) {
            if (containerClass != null && containerClass.isInstance(ancestor)) return (ViewGroup) ancestor;
            ancestor = ancestor.getParent() instanceof View parent ? parent : null;
        }
        return MergedTileGridHooks.root(view);
    }

    public static float scaleRadius(View view, float radius) {
        if (Boolean.TRUE.equals(restoringRadius.get()) || !ratioEnabled(view)) return radius;
        Float surfaceScale = MergedTileGridHooks.surfaceScale(view);
        return radius * (surfaceScale != null ? surfaceScale : areaScale(view));
    }

    private static String iconSizeField(View icon) {
        String cached = iconSizeFields.get(icon.getClass());
        if (cached != null) return cached;
        // Both names ship in ColorOS 16; resolve the actual field, not the API level.
        try {
            XposedHelpers.findField(icon.getClass(), "iconSizePx");
            iconSizeFields.put(icon.getClass(), "iconSizePx");
            return "iconSizePx";
        } catch (NoSuchFieldError absent) {
            iconSizeFields.put(icon.getClass(), "mIconSizePx");
            return "mIconSizePx";
        }
    }

    private static int nativeIconSize(View icon) {
        return XposedHelpers.getIntField(icon, iconSizeField(icon));
    }

    private static void normalizeIconScale(View icon) {
        rememberIconTransform(icon);
        if (icon.getScaleX() != 1f) icon.setScaleX(1f);
        if (icon.getScaleY() != 1f) icon.setScaleY(1f);
    }

    private static int updateIconSize(View icon) {
        if (!iconSizes.containsKey(icon)) iconSizes.put(icon, nativeIconSize(icon));
        int id = icon.getResources().getIdentifier("qs_tile_icon_size", "dimen", "com.android.systemui");
        int base = id != 0 ? icon.getResources().getDimensionPixelSize(id) : iconSizes.get(icon);
        int size = Math.max(1, Math.round(areaScale(icon) * iconFactor(icon) * base));
        XposedHelpers.setIntField(icon, iconSizeField(icon), size);
        normalizeIconScale(icon);
        return size;
    }

    private static boolean syncIconSize(View icon, View stopAncestor) {
        int current = nativeIconSize(icon);
        float scaleX = icon.getScaleX(), scaleY = icon.getScaleY();
        int target = updateIconSize(icon);
        boolean highlight = icon.getParent() instanceof View frame
                && frame.getParent() instanceof View tile && highlightClass.isInstance(tile);
        boolean childMismatch = icon instanceof ViewGroup group && group.getChildCount() > 0
                && group.getChildAt(0).getMeasuredHeight() > 0
                && group.getChildAt(0).getMeasuredHeight() != target;
        boolean sizeMismatch = current != target
                || (icon.getMeasuredHeight() > 0 && icon.getMeasuredHeight() != target)
                || (!highlight && icon.getMeasuredWidth() > 0 && icon.getMeasuredWidth() != target)
                || childMismatch;
        if (sizeMismatch) {
            for (View currentView = icon; currentView != null && currentView != stopAncestor;
                    currentView = currentView.getParent() instanceof View parent ? parent : null) {
                currentView.forceLayout();
            }
            return true;
        }
        return scaleX != icon.getScaleX() || scaleY != icon.getScaleY();
    }

    static void syncTileIcon(View tile) {
        if (normalTileClass == null || !normalTileClass.isInstance(tile) || !ratioEnabled(tile)) return;
        View icon = field(tile, "mIcon");
        if (icon != null && iconClass.isInstance(icon) && syncIconSize(icon, tile)) {
            tile.forceLayout();
        }
    }

    static void invalidateGeometry(ViewGroup root) {
        if (root != null) geometryPasses.remove(root);
    }

    private static IconTransform rememberIconTransform(View view) {
        IconTransform original = iconTransforms.get(view);
        if (original == null) { original = new IconTransform(view); iconTransforms.put(view, original); }
        return original;
    }

    private static final class IconTransform {
        final float scaleX, scaleY, translationY;
        final ImageView.ScaleType scaleType;
        IconTransform(View view) {
            scaleX = view.getScaleX(); scaleY = view.getScaleY(); translationY = view.getTranslationY();
            scaleType = view instanceof ImageView image ? image.getScaleType() : null;
        }
        void restore(View view) {
            view.setScaleX(scaleX); view.setScaleY(scaleY); view.setTranslationY(translationY);
            if (scaleType != null && view instanceof ImageView image) image.setScaleType(scaleType);
        }
    }

    static float contentScale(View view) { return areaScale(view); }

    private static float areaScale(View view) {
        ViewGroup grid = MergedTileGridHooks.root(view);
        ViewGroup root = grid == null ? mergedRoot(view) : null;
        if (grid != null) {
            WeakReference<ViewGroup> cached = gridCards.get(grid);
            root = cached != null ? cached.get() : null;
            if (!isUsableCardHost(root, grid)) {
                root = null;
                ViewGroup fallback = null;
                for (ViewGroup candidate : hosts.keySet()) {
                    if (candidate == null || candidate.getRootView() != grid.getRootView()) continue;
                    if (isUsableCardHost(candidate, grid)) {
                        root = candidate;
                        gridCards.put(grid, new WeakReference<>(candidate));
                        break;
                    }
                    if (fallback == null && contentWidth(candidate) > 0) fallback = candidate;
                }
                if (root == null && fallback != null) {
                    root = fallback;
                    gridCards.put(grid, new WeakReference<>(fallback));
                }
            }
        }
        if (root != null) {
            Float scale = cardScales.get(root);
            if (scale != null) return scale;
            if (contentWidth(root) > 0) return calculateCardScale(root);
        }
        return grid != null ? calculateGridCardScale(grid) : 1f;
    }

    private static boolean isUsableCardHost(ViewGroup candidate, ViewGroup grid) {
        return candidate != null && candidate.isAttachedToWindow()
                && candidate.getRootView() == grid.getRootView()
                && (cardScales.containsKey(candidate) || contentWidth(candidate) > 0);
    }

    private static float calculateGridCardScale(ViewGroup grid) {
        int width = MergedTileGridHooks.contentWidth(grid);
        if (width <= 0) width = contentWidth(grid);
        if (width <= 0) return 1f;
        int gap = Math.round(width * gapFraction(grid));
        float column = grid.getResources().getConfiguration().smallestScreenWidthDp >= 600
                && !MergedSplitShadeHooks.phoneLayout(grid)
                ? (width - 5f * gap) / 6f
                : (width - 3f * gap) / 4f;
        android.content.res.Resources resources = MergedLandscapeHooks.resources(grid);
        int id = resources.getIdentifier("qs_footer_hl_tile_height_with_volume", "dimen", "com.android.systemui");
        int reference = id != 0 ? resources.getDimensionPixelSize(id) : 0;
        return column > 0 && reference > 0 ? column / reference : 1f;
    }

    private static float calculateCardScale(ViewGroup root) {
        int width = contentWidth(root);
        if (width <= 0) return 1f;
        int gap = Math.round(width * gapFraction(root));
        // 一个网格单位的栏宽，也是比例布局中 2×1 卡片的高度。
        ViewGroup holder = (ViewGroup) field(root, "mFirstTileContainer");
        // 平板端 6 列: 栏宽 = (可用宽度 - 5*栏间距) / 6。
        float column = root.getResources().getConfiguration().smallestScreenWidthDp >= 600
                && !MergedSplitShadeHooks.phoneLayout(root)
                ? (width - 5f * gap) / 6f
                : (holder != null && holder.getMeasuredWidth() > 0
                    ? (holder.getMeasuredWidth() - gap) / 2f : (width - 3f * gap) / 4f);
        int reference = 0;
        for (String name : new String[]{"mFirstTileContainer", "mSecondTileContainer"}) {
            ViewGroup tiles = (ViewGroup) field(root, name);
            if (tiles == null) continue;
            for (int i = 0; i < tiles.getChildCount(); i++) {
                View tile = tiles.getChildAt(i);
                if (highlightClass.isInstance(tile)) {
                    // setBgSize 根据当前系统配置读取固定高度；不使用被我们改写的布局高度。
                    reference = XposedHelpers.getIntField(tile, "mBgHeight");
                    if (reference > 0) break;
                }
            }
            if (reference > 0) break;
        }
        if (MergedLandscapeHooks.enabled(root) || reference <= 0) {
            // 横屏采用竖屏宽度和比例布局，内容也必须以竖屏标准卡片高度为基准。
            // 原生 mBgHeight 在媒体模式下由 66dp 降为 52dp；将其用于分母会额外
            // 放大字体、图标和内部间距，而卡片外框仍由同一个网格栏宽决定。
            android.content.res.Resources resources = MergedLandscapeHooks.resources(root);
            int id = resources.getIdentifier("qs_footer_hl_tile_height_with_volume", "dimen", "com.android.systemui");
            if (id != 0) reference = resources.getDimensionPixelSize(id);
        }
        return column > 0 && reference > 0 ? column / reference : 1f;
    }

    private static boolean isTileSurface(View view) {
        View ancestor = view.getParent() instanceof View parent ? parent : null;

        while (ancestor != null && !normalTileClass.isInstance(ancestor) && !highlightClass.isInstance(ancestor))
            ancestor = ancestor.getParent() instanceof View parent ? parent : null;
        return ancestor != null && (view == field(ancestor, "mIconFrame") || view == field(ancestor, "mBg"));
    }

    private static boolean sliderLayout(View view) {
        return view.getClass().getName().equals("com.oplus.systemui.qs.widget.OplusQsToggleSliderLayout");
    }

    private static void ensureLayoutListener(View view) {
        if (!layoutListeners.containsKey(view)) {
            layoutListeners.put(view, true);
            view.addOnLayoutChangeListener(layoutListener);
        }
    }

    private static void adjustLayout(View view) {
        if (sliderLayout(view)) {
            View toggle = field(view, "toggleView");
            if (toggle != null && toggle.getClass().getName().equals("com.oplus.systemui.qs.base.seek.ClipBrightnessView")) {
                IconTransform original = rememberIconTransform(toggle);
                float scale = areaScale(toggle) * iconFactor(toggle);
                toggle.setScaleX(original.scaleX * scale); toggle.setScaleY(original.scaleY * scale);
                toggle.setTranslationY(original.translationY - (scale - 1f) * toggle.getHeight() / 2f);
            } else if (toggle instanceof ImageView image) {
                rememberIconTransform(toggle);
                if (image.getScaleType() != ImageView.ScaleType.FIT_CENTER) image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            }
        } else if (view.getParent() instanceof View tile && normalTileClass.isInstance(tile)
                && view == field(tile, "mIconFrame") && XposedHelpers.getBooleanField(tile, "mCollapsedView")) {
            View icon = field(tile, "mIcon"), background = field(tile, "mBg");
            int left = background.getLeft() + (background.getWidth() - icon.getMeasuredWidth()) / 2;
            int top = background.getTop() + (background.getHeight() - icon.getMeasuredHeight()) / 2;
            if (icon.getLeft() != left || icon.getTop() != top
                    || icon.getWidth() != icon.getMeasuredWidth() || icon.getHeight() != icon.getMeasuredHeight())
                icon.layout(left, top, left + icon.getMeasuredWidth(), top + icon.getMeasuredHeight());
        }
    }

    private static boolean applyGeometry(View view, ViewGroup root) {
        boolean changed = false;
        if (iconClass.isInstance(view)) {
            changed |= syncIconSize(view, root);
        }
        if (view instanceof ImageView && !isTileSurface(view)) {
            // 图片图标仅调整绘制大小，保留布局及触摸区域；QSIconView 自行调整 iconSizePx。
            View ancestor = view;
            boolean qsIcon = false;
            while (ancestor != root && ancestor != null) {
                if (iconClass.isInstance(ancestor)) { qsIcon = true; break; }
                ancestor = ancestor.getParent() instanceof View parent ? parent : null;
            }
            int cover = view.getResources().getIdentifier("oplus_media_cover_image", "id", "com.android.systemui");
            if (!qsIcon && (cover == 0 || view.getId() != cover)) {
                IconTransform original = rememberIconTransform(view);
                float factor = iconFactor(view);
                view.setScaleX(original.scaleX * factor); view.setScaleY(original.scaleY * factor);
            }
        }
        if (sliderLayout(view) || (view.getParent() instanceof View tile && normalTileClass.isInstance(tile)
                && view == field(tile, "mIconFrame"))) {
            ensureLayoutListener(view);
            adjustLayout(view);
        }
        // 区域外框与磁贴之间的间距由网格计算；这里只缩放卡片内部布局。
        if (view != root && view.getParent() != root
                && !(containerClass.isInstance(root) && view.getParent() instanceof View parent && parent == field(root, "mQsSeekBarContainer"))) {
            Geometry original = geometry.get(view);
            if (original == null) {
                boolean icon = view instanceof ImageView || iconClass.isInstance(view);
                if (view.getParent() instanceof View parent && normalTileClass.isInstance(parent))
                    icon |= view == field(parent, "mIconFrame");
                if (view.getParent() instanceof View parent
                        && parent.getClass().getName().equals("com.oplus.systemui.qs.widget.OplusQsToggleSliderLayout"))
                    icon |= view == field(parent, "toggleView");
                original = new Geometry(view, icon);
                geometry.put(view, original);
            }
            float scale = areaScale(view);
            float densityScale = view.getResources().getDisplayMetrics().density / original.density;
            changed = original.apply(view, scale * densityScale,
                    (isTileSurface(view) ? scaleRadius(view, 1f) : scale) * densityScale);

        }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++)
            changed |= applyGeometry(group.getChildAt(i), root);
        return changed;
    }

    private static final class Geometry {
        final int width, height, start, end, top, bottom, paddingStart, paddingEnd, paddingTop, paddingBottom;
        final boolean icon, margin, labelGroup, labelContainer;
        final boolean includeFontPadding;
        final float density, fontScale;
        final float textSize;
        Geometry(View view, boolean icon) {
            this.icon = icon;
            includeFontPadding = view instanceof TextView text && text.getIncludeFontPadding();
            labelContainer = MergedTileGridHooks.root(view) != null
                    && view.getClass().getName().equals("com.oplus.systemui.qs.base.tile.ButtonRelativeLayout")
                    && view.getParent() instanceof View tile && normalTileClass.isInstance(tile);
            labelGroup = MergedTileGridHooks.root(view) != null
                    && view.getId() == view.getResources().getIdentifier("label_group", "id", "com.android.systemui");
            density = view.getResources().getDisplayMetrics().density;
            fontScale = view.getResources().getConfiguration().fontScale;
            // 前两张高亮磁贴保留系统字号；仅下方普通磁贴随网格缩放文字。
            textSize = view instanceof TextView text && MergedTileGridHooks.root(view) != null
                    ? text.getTextSize() : 0f;
            ViewGroup.LayoutParams lp = view.getLayoutParams();
            width = lp.width; height = lp.height;
            margin = lp instanceof ViewGroup.MarginLayoutParams;
            ViewGroup.MarginLayoutParams m = margin ? (ViewGroup.MarginLayoutParams) lp : null;
            start = margin ? m.getMarginStart() : 0; end = margin ? m.getMarginEnd() : 0;
            top = margin ? m.topMargin : 0; bottom = margin ? m.bottomMargin : 0;
            paddingStart = view.getPaddingStart(); paddingEnd = view.getPaddingEnd();
            paddingTop = view.getPaddingTop(); paddingBottom = view.getPaddingBottom();
        }
        boolean applyText(TextView view, float scale) {
            if (textSize <= 0f) return false;
            float currentFontScale = view.getResources().getConfiguration().fontScale;
            float size = textSize * scale * (fontScale > 0 ? currentFontScale / fontScale : 1f);
            if (Math.abs(view.getTextSize() - size) < .01f) return false;
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
            return true;
        }
        boolean apply(View view, float scale) { return apply(view, scale, scale, true); }
        boolean apply(View view, float scale, float sizeScale) { return apply(view, scale, sizeScale, false); }
        boolean apply(View view, float scale, float sizeScale, boolean restore) {
            ViewGroup.LayoutParams lp = view.getLayoutParams();
            boolean changed = view instanceof TextView text && applyText(text, scale);
            if (textSize > 0f && view instanceof TextView text) {
                boolean fontPadding = restore && includeFontPadding;
                if (text.getIncludeFontPadding() != fontPadding) { text.setIncludeFontPadding(fontPadding); changed = true; }
            }
            if (labelContainer && restore && lp.width != width) { lp.width = width; changed = true; }
            if (icon) {
                int w = width > 0 ? Math.max(1, Math.round(width * sizeScale)) : width;
                int h = height > 0 ? Math.max(1, Math.round(height * sizeScale)) : height;
                if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; changed = true; }
            }
            if (margin && lp instanceof ViewGroup.MarginLayoutParams m) {
                // 名称组取消额外两侧留白，为四个汉字及展开箭头保留宽度。
                float inset = labelGroup && !restore ? 0f : Float.MAX_VALUE;
                int s = Math.round(Math.min(start * scale, inset)), e = Math.round(Math.min(end * scale, inset));
                int t = Math.round(top * scale), b = Math.round(bottom * scale);
                if (m.getMarginStart() != s || m.getMarginEnd() != e || m.topMargin != t || m.bottomMargin != b) {
                    m.setMarginStart(s); m.setMarginEnd(e); m.topMargin = t; m.bottomMargin = b; changed = true;
                }
            }
            if (changed) view.setLayoutParams(lp);
            int s = Math.round(paddingStart * scale), e = Math.round(paddingEnd * scale);
            int t = Math.round(paddingTop * scale), b = Math.round(paddingBottom * scale);
            if (labelContainer && !restore) {
                t = Math.min(t, Math.round(2f * view.getResources().getDisplayMetrics().density * areaScale(view)));
                IconTransform original = rememberIconTransform(view);
                float translation = original.translationY + 8f * view.getResources().getDisplayMetrics().density;
                if (view.getTranslationY() != translation) view.setTranslationY(translation);
            }
            // 名称双目标区域由原生 updateLabelPadding 的定向 hook 按实时状态管理。
            if ((!nativeLabelPadding.containsKey(view) || restore)
                    && (view.getPaddingStart() != s || view.getPaddingEnd() != e || view.getPaddingTop() != t || view.getPaddingBottom() != b)) {
                view.setPaddingRelative(s, t, e, b); changed = true;
            }
            return changed;
        }
    }

    private static void applyRadii(View view) {
        if (highlightClass.isInstance(view) || normalTileClass.isInstance(view) || mediaClass.isInstance(view)) applyOutline(view);
        if (view.getClass().getName().equals("com.oplus.systemui.qs.widget.OplusQsToggleSliderLayout")) {
            Float normal = QsHooks.resolveQsCornerRadiusPx(view);
            float nativeRadius = normal != null ? normal : ((Number) XposedHelpers.callMethod(view, "getRadius")).floatValue();
            float scaled = normal != null ? normal : scaleRadius(view, nativeRadius);
            Float previous = sliderRadii.get(view);
            if (previous == null || Float.compare(previous, scaled) != 0) {
                updateSliderRadius(view);
                sliderRadii.put(view, scaled);
            }
        }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) applyRadii(group.getChildAt(i));
    }

    private static void updateSliderRadius(View view) {
        try {
            XposedHelpers.callMethod(view, "updateCornerRadius");
        } catch (NoSuchMethodError oldSystemUi) {
            // ColorOS 15 recomputes slider corners through its personality callback.
            // Re-run that native path using the current shape and current resources.
            try {
                Object personality = XposedHelpers.getObjectField(view, "personalityManagerEx");
                XposedHelpers.callMethod(view, "onShapeChanged",
                        XposedHelpers.callMethod(personality, "getLastShapeType"));
            } catch (NoSuchFieldError | NoSuchMethodError unsupportedSystemUi) {
                view.invalidateOutline();
                view.invalidate();
            }
        }
    }

    private static Object nativeOutlineSource(View view, Object source) {
        if (highlightClass.isInstance(view) && mergedRoot(view) != null) {
            Object nativeOutline = QsHooks.nativeMergedHighlightOutline();
            if (nativeOutline != null && roundRectClass.isInstance(nativeOutline)) return nativeOutline;
        }
        return source;
    }

    private static Float customHighlightRadius(View view) {
        if (mediaClass.isInstance(view)) return mediaCornerRadius(view);
        return highlightClass.isInstance(view) && mergedRoot(view) != null ? QsHooks.resolveQsCornerRadiusPx(view) : null;
    }

    private static Float mediaCornerRadius(View media) {
        Integer percent = QsHooks.qsCornerRadiusPercent();
        if (percent == null) return null;
        WeakReference<View> reference = mediaUnitCards.get(media);
        View unit = reference == null ? null : reference.get();
        if (unit == null || !unit.isAttachedToWindow() || unit.getRootView() != media.getRootView()) {
            unit = findUnitCardBackground(media.getRootView());
            if (unit != null) mediaUnitCards.put(media, new WeakReference<>(unit));
        }
        int width = unit == null ? 0 : unit.getWidth();
        if (width <= 0) {
            // The expanded 1x1 tile uses type 0 in OplusQSTileBaseViewImpl.
            // This also works before its grid has completed the first layout.
            Class<?> sizes = XposedHelpers.findClassIfExists("com.oplus.systemui.qs.helper.OplusQSTileSizeHelper", media.getClass().getClassLoader());
            if (sizes != null) width = ((Number) XposedHelpers.callStaticMethod(sizes, "getQsTileSize", media.getContext(), 0)).intValue();
        }
        return width > 0 ? width * percent / 100f : null;
    }

    private static View findUnitCardBackground(View view) {
        if (normalTileClass.isInstance(view) && !highlightClass.isInstance(view) && view.isShown()) {
            View background = field(view, "mBg");
            if (background != null && background.getWidth() > 0
                    && Math.abs(background.getWidth() - background.getHeight()) <= 1) return background;
        }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View background = findUnitCardBackground(group.getChildAt(i));
            if (background != null) return background;
        }
        return null;
    }

    private static Object outlineProvider(View view, Object source) {
        Float custom = customHighlightRadius(view);
        if (custom != null) {

            Class<?> constant = XposedHelpers.findClass(
                    "com.oplus.systemui.qs.base.res.util.QSConstant", view.getClass().getClassLoader());
            return XposedHelpers.callStaticMethod(constant, "getSmoothRoundRectOutlineProvider", view.getContext(), custom);
        }
        float radius = scaleRadius(view, ((Number) XposedHelpers.callMethod(source, "getCornerRadius")).floatValue());
        return XposedHelpers.newInstance(roundRectClass, radius, XposedHelpers.callMethod(source, "getCornerWeight"));
    }

    private static void refreshHighlightRadii(View view) {
        if ((highlightClass.isInstance(view) || mediaClass.isInstance(view)) && customHighlightRadius(view) != null) applyOutline(view);
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) refreshHighlightRadii(group.getChildAt(i));
    }

    private static void applyOutline(View view) {
        if (roundRectClass == null) return;
        if (mediaClass.isInstance(view)) { mediaHosts.put(view, true); ensureLayoutListener(view); }
        Object drawable = XposedHelpers.getObjectField(view, (highlightClass.isInstance(view) || normalTileClass.isInstance(view)) ? "mBgDrawable" : "transitionDrawable");
        Object current = XposedHelpers.callMethod(drawable, "getPathProvider");
        RadiusState state = radii.get(view);
        Object source = state != null && state.drawable.get() == drawable && current == state.installed ? state.source : current;
        source = nativeOutlineSource(view, source);
        if (source == null || !roundRectClass.isInstance(source)) return;
        Object provider = outlineProvider(view, source);
        float scaled = ((Number) XposedHelpers.callMethod(provider, "getCornerRadius")).floatValue();
        if (state != null && state.drawable.get() == drawable && current == state.installed
                && source == state.source && Float.compare(state.radius, scaled) == 0) return;
        XposedHelpers.callMethod(drawable, "setPathProvider", provider);
        updateMediaLightCorners(view, drawable, provider);
        radii.put(view, new RadiusState(drawable, source, provider, scaled));
        view.invalidateOutline(); view.invalidate();
    }

    private static void updateMediaLightCorners(View view, Object drawable, Object provider) {
        if (mediaClass.isInstance(view) && mediaBackdropClass != null && mediaBackdropClass.isInstance(drawable)) {
            float radius = ((Number) XposedHelpers.callMethod(provider, "getCornerRadius")).floatValue();
            XposedHelpers.callMethod(drawable, "setCornerParams",
                    radius, XposedHelpers.callMethod(provider, "getCornerWeight"));
            if (Float.compare(radius, lastMediaRadiusDiagnostic) != 0) {
                lastMediaRadiusDiagnostic = radius;
                XposedBridge.log("qs media corner radius applied: radius=" + radius);
            }
        }
    }

    private static void restoreRadius(View view) {
        RadiusState state = radii.remove(view);
        if (state != null) {
            Object drawable = state.drawable.get();
            if (drawable != null && XposedHelpers.callMethod(drawable, "getPathProvider") == state.installed) {
                XposedHelpers.callMethod(drawable, "setPathProvider", state.source);
                updateMediaLightCorners(view, drawable, state.source);
            }
            view.invalidateOutline(); view.invalidate();
        }
        if (sliderRadii.remove(view) != null) {
            restoringRadius.set(true);
            try { updateSliderRadius(view); }
            finally { restoringRadius.remove(); }
        }
    }

    private static final class RadiusState {
        final WeakReference<Object> drawable;
        final Object source, installed;
        final float radius;
        int left = Integer.MIN_VALUE, top, right, bottom;
        RadiusState(Object drawable, Object source, Object installed, float radius) {
            this.drawable = new WeakReference<>(drawable); this.source = source;
            this.installed = installed; this.radius = radius;
        }
    }

    private static final class GeometryPass {
        final int width, children, orientation;
        final float density, fontScale, scale, surfaceScale, iconFactor;
        final long tiles;
        GeometryPass(ViewGroup root) {
            width = root.getMeasuredWidth(); children = root.getChildCount();
            orientation = root.getResources().getConfiguration().orientation;
            density = root.getResources().getDisplayMetrics().density;
            fontScale = root.getResources().getConfiguration().fontScale;
            scale = areaScale(root); iconFactor = iconFactor(root);
            Float surface = MergedTileGridHooks.surfaceScale(root);
            surfaceScale = surface != null ? surface : scale;
            long identity = 0;
            for (int i = 0; i < children; i++) {
                View child = root.getChildAt(i);
                identity = identity * 31 + System.identityHashCode(child);
                if (containerClass.isInstance(root) && child instanceof ViewGroup group)
                    for (int j = 0; j < group.getChildCount(); j++) identity = identity * 31 + System.identityHashCode(group.getChildAt(j));
            }
            tiles = identity;
        }
        boolean same(GeometryPass previous) {
            return previous != null && width == previous.width && children == previous.children && tiles == previous.tiles
                    && orientation == previous.orientation
                    && density == previous.density && fontScale == previous.fontScale && scale == previous.scale
                    && surfaceScale == previous.surfaceScale && iconFactor == previous.iconFactor;
        }
    }
    private static boolean applyGeometryIfNeeded(ViewGroup root) {
        GeometryPass current = new GeometryPass(root);
        if (current.same(geometryPasses.get(root))) return false;
        geometryPasses.put(root, current);
        boolean changed = applyGeometry(root, root);
        applyRadii(root);
        return changed;
    }
    static void applyGridGeometry(ViewGroup root) { applyGeometryIfNeeded(root); }
    static void refreshPaths(ViewGroup root) {
        refreshChangedPaths(root);
    }
    private static void refreshChangedPaths(View view) {
        // Percentages must follow the final laid-out short edge, not old bounds.
        if (customHighlightRadius(view) != null) applyOutline(view);
        RadiusState state = radii.get(view);
        Object drawable = state != null ? state.drawable.get() : null;
        if (drawable instanceof Drawable background) {
            Rect bounds = background.getBounds();
            // 模糊配置更新成本较高；仅新路径或真实边界改变时同步，避免展开动画每帧重建。
            if (bounds.width() > 0 && bounds.height() > 0 && (state.left != bounds.left
                    || state.top != bounds.top || state.right != bounds.right || state.bottom != bounds.bottom)) {
                state.left = bounds.left; state.top = bounds.top; state.right = bounds.right; state.bottom = bounds.bottom;
                XposedHelpers.callMethod(drawable, "invalidatePath");
                view.invalidateOutline(); view.invalidate();
            }
        }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++)
            refreshChangedPaths(group.getChildAt(i));
    }
    static void restoreGridGeometry(ViewGroup root) { restore(root); }

    private static void restore(ViewGroup root) {
        cardScales.remove(root);
        geometryPasses.remove(root);
        for (View view : new ArrayList<>(iconTransforms.keySet())) if (view != null && mergedRoot(view) == root) {
            IconTransform original = iconTransforms.remove(view);
            if (original != null) original.restore(view);
        }
        for (View view : new ArrayList<>(iconSizes.keySet())) if (view != null && mergedRoot(view) == root) {
            Integer original = iconSizes.remove(view);
            if (original != null) {
                try { XposedHelpers.setIntField(view, "iconSizePx", original); }
                catch (Throwable oldSystemUi) { XposedHelpers.setIntField(view, "mIconSizePx", original); }
            }
            view.requestLayout();
        }
        for (View view : new ArrayList<>(geometry.keySet())) if (view != null && mergedRoot(view) == root) {
            Geometry original = geometry.remove(view);
            if (original != null) original.apply(view, 1f);
        }
        ArrayList<View> radiusViews = new ArrayList<>(radii.keySet());
        radiusViews.addAll(sliderRadii.keySet());
        for (View view : radiusViews) if (view != null && mergedRoot(view) == root) restoreRadius(view);
        for (View view : new ArrayList<>(originals.keySet())) {
            if (view == null) continue;
            View ancestor = view;
            while (ancestor != root && ancestor.getParent() instanceof View parent) ancestor = parent;
            if (ancestor == root) {
                Original original = originals.remove(view);
                if (original != null) original.restore(view);
            }
        }
    }

    public static void refresh() {
        handler.post(() -> {
            // A visible separated media panel may predate hot reload and is not
            // contained in the merged QS hosts restored by older module versions.
            try {
                Object global = XposedHelpers.callStaticMethod(Class.forName("android.view.WindowManagerGlobal"), "getInstance");
                Object roots = XposedHelpers.getObjectField(global, "mViews");
                if (roots instanceof java.util.Collection<?> list) for (Object root : new ArrayList<>(list))
                    if (root instanceof View view) collectMediaHosts(view);
            } catch (Throwable error) { log("qs media radius discovery failed: " + error); }
            MergedSplitShadeHooks.refresh();
            MergedLandscapeHooks.refresh();
            MergedTileGridHooks.refresh();
            for (ViewGroup root : new ArrayList<>(hosts.keySet())) {
                if (root == null) continue;
                if (!mediaTilesOnTop(root)) restoreMediaTiles(root);
                if (!ratioEnabled(root)) restore(root);
                cardScales.remove(root);
                geometryPasses.remove(root);
                // A radius-only change must update paths even if geometry is unchanged.
                if (ratioEnabled(root)) applyRadii(root);
                else refreshHighlightRadii(root);
                root.requestLayout();
            }
            for (View media : new ArrayList<>(mediaHosts.keySet())) if (media != null) {
                if (customHighlightRadius(media) != null || (mergedRoot(media) != null && ratioEnabled(media))) applyOutline(media);
                else restoreRadius(media);
            }
        });
    }

    private static void collectMediaHosts(View view) {
        if (mediaClass == null) return;
        if (mediaClass.isInstance(view)) { mediaHosts.put(view, true); ensureLayoutListener(view); return; }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) collectMediaHosts(group.getChildAt(i));
    }

    public static Object captureHotReloadHosts() {
        ArrayList<Object> views = new ArrayList<>(hosts.keySet());
        views.addAll(MergedTileGridHooks.capture());
        views.addAll(MergedSplitShadeHooks.capture());
        views.addAll(mediaHosts.keySet());
        return views;
    }
    public static void restoreHotReloadHosts(Object state) {
        if (state instanceof Iterable<?> views) {
            MergedSplitShadeHooks.restoreHosts(views);
            MergedTileGridHooks.restoreHosts(views);
            for (Object view : views) if (view instanceof ViewGroup root && containerClass.isInstance(root)) hosts.put(root, true);
            for (Object view : views) if (view instanceof View media && mediaClass.isInstance(media)) {
                mediaHosts.put(media, true); ensureLayoutListener(media);
            }
        }
        refresh();
    }
    public static void cleanupForHotReload() {
        for (ViewGroup root : new ArrayList<>(mediaTilePlacements.keySet())) if (root != null) {
            restoreMediaTiles(root);
            root.requestLayout();
        }
        MergedSplitShadeHooks.cleanup();
        MergedLandscapeHooks.cleanup();
        handler.removeCallbacksAndMessages(null);
        for (View view : new ArrayList<>(layoutListeners.keySet())) if (view != null) view.removeOnLayoutChangeListener(layoutListener);
        layoutListeners.clear(); nativeLabelPadding.clear();
        MergedTileGridHooks.cleanup();
        for (ViewGroup root : new ArrayList<>(hosts.keySet())) if (root != null) restore(root);
        for (View media : new ArrayList<>(mediaHosts.keySet())) if (media != null) restoreRadius(media);
        mediaHosts.clear();
        mediaUnitCards.clear();
        MergedPhoneCardLayout.cleanup();
        cardScales.clear(); gridCards.clear(); geometryPasses.clear();
        hosts.clear(); originals.clear(); radii.clear(); sliderRadii.clear(); geometry.clear(); iconSizes.clear(); iconTransforms.clear(); iconSizeFields.clear();
    }

    private static final class Original {
        final int height, topToTop, start, end, top, bottom;
        final String ratio;
        final boolean constraint;
        Original(View view) {
            ViewGroup.LayoutParams lp = view.getLayoutParams();
            height = lp.height;
            ViewGroup.MarginLayoutParams margins = lp instanceof ViewGroup.MarginLayoutParams m ? m : null;
            start = margins != null ? margins.getMarginStart() : 0;
            end = margins != null ? margins.getMarginEnd() : 0;
            top = margins != null ? margins.topMargin : 0;
            bottom = margins != null ? margins.bottomMargin : 0;
            constraint = constraintParamsClass.isInstance(lp);
            topToTop = constraint ? XposedHelpers.getIntField(lp, "topToTop") : -1;
            ratio = constraint ? (String) XposedHelpers.getObjectField(lp, "dimensionRatio") : null;
        }
        void restore(View view) {
            ViewGroup.LayoutParams lp = view.getLayoutParams();
            lp.height = height;
            if (lp instanceof ViewGroup.MarginLayoutParams margins) {
                margins.setMarginStart(start); margins.setMarginEnd(end);
                margins.topMargin = top; margins.bottomMargin = bottom;
            }
            if (constraint) {
                XposedHelpers.setIntField(lp, "topToTop", topToTop);
                XposedHelpers.setObjectField(lp, "dimensionRatio", ratio);
            }
            view.setLayoutParams(lp);
        }
    }
}
