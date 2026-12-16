package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.graphics.Paint;
import android.graphics.Rect;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import android.view.View;
import android.view.ViewGroup;
import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.util.ArrayList;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

final class MergedTileGridHooks {
    private static Class<?> tileClass, headerClass, quickControllerClass, customizerClass;
    private static final int SIX_COLUMN_MIN_TILES = 8;
    private static final int HIGHLIGHT_TILE_COUNT = 2;
    private static final WeakHashMap<View, CharSequence> customizerHints = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, Boolean> pagedPages = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, Boolean> columnHosts = new WeakHashMap<>();
    private static final WeakHashMap<Object, Boolean> quickControllers = new WeakHashMap<>();
    private static final ThreadLocal<Boolean> restoringColumns = new ThreadLocal<>();
    private static Boolean lastFourColumns, lastRatio, lastLandscapeSwap;
    private static final WeakHashMap<Object, Runnable> pendingAnimations = new WeakHashMap<>();
    private static final WeakHashMap<Object, Long> animatorGeometry = new WeakHashMap<>();
    private static final WeakHashMap<Object, Integer> fixedAnimators = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, Original> hosts = new WeakHashMap<>();
    private static final WeakHashMap<View, PanelClip> panelClips = new WeakHashMap<>();
    private static final String[] FIELDS = {"mCellWidth", "mCellHeight", "mResourceCellHeight", "mEstimatedCellHeight", "mCellMarginHorizontal", "mCellMarginVertical", "mSidePadding"};

    static void hook(XC_LoadPackage.LoadPackageParam pkg) {
        hookCustomizerMinimum(pkg);
        try {
            tileClass = QsClassCompat.find("com.android.systemui.qs.TileLayout", pkg.classLoader);
            headerClass = QsClassCompat.find("com.oplus.systemui.qs.widget.OplusHeaderTileLayout", pkg.classLoader);
            quickControllerClass = QsClassCompat.find("com.android.systemui.qs.QuickQSPanelController", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.OplusQSPanelContainer", pkg.classLoader,
                    "updateQSBounds", Rect.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            View panel = (View) XposedHelpers.getObjectField(p.thisObject, "mQSPanel");
                            if (panel == null) return;
                            p.args[0] = updatePanelClip(panel, (Rect) p.args[0]);
                        }
                    });
            hookLegacyPanelClip(pkg);
            XposedHelpers.findAndHookMethod(quickControllerClass, "onInit", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (quickControllerClass.isInstance(p.thisObject)) quickControllers.put(p.thisObject, true);
                }
            });
            XposedHelpers.findAndHookDeclaredMethod(QsClassCompat.find("com.android.systemui.qs.QuickQSPanel", pkg.classLoader), "getNumQuickTiles", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (forceColumns((View) p.thisObject)) p.setResult(forcedColumns((View) p.thisObject));

                }
            });
            XposedHelpers.findAndHookDeclaredMethod(tileClass, "updateColumns", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) { p.setObjectExtra("oldColumns", integer(p.thisObject, "mColumns")); }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    ViewGroup root = (ViewGroup) p.thisObject;
                    if (!isGrid(root)) return;
                    columnHosts.put(root, true);
                    if (!forceColumns(root) || headerClass.isInstance(root)) return;
                    int columns = forcedColumns(root);
                    XposedHelpers.setIntField(root, "mColumns", columns);
                    p.setResult((Integer) p.getObjectExtra("oldColumns") != columns);
                }
            });
            // 区域顶部间距同时用于容器高度计算与展开位置，不仅修改最终视觉坐标。
            XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.OplusQSPanelContainer", pkg.classLoader,
                    "getTopGap", float.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (!MergedCardRatioHooks.ratioEnabled((View) p.thisObject)) return;
                            Float gap = MergedCardRatioHooks.regionGap((View) p.thisObject);
                            if (gap != null) p.setResult(gap);
                        }
                    });
            XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.OplusQSPanelContainer", pkg.classLoader,
                    "updateViewState", float.class, float.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (MergedCardRatioHooks.ratioEnabled((View) p.thisObject)
                                    && !readBool(KEY_QS_MERGED_TILE_SCALE_ANIMATION, false)) p.args[1] = 1f;
                        }

                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            if (!MergedCardRatioHooks.ratioEnabled((View) p.thisObject)
                                    || (Float) p.args[0] < 1f) return;

                            Object quickPanel = XposedHelpers.getObjectField(p.thisObject, "mQQSPanel");
                            Object fullPanel = XposedHelpers.getObjectField(p.thisObject, "mQSPanel");
                            for (Object panel : new Object[]{quickPanel, fullPanel}) if (panel instanceof View view) {
                                view.setScaleX(1f);
                                view.setScaleY(1f);
                            }
                        }
                    });
            XC_MethodHook animatorUpdate = new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            Object scaleAnimator = null;
                            try { scaleAnimator = XposedHelpers.getObjectField(p.thisObject, "mQQSTileScaleAnimator"); }
                            catch (Throwable oldSystemUi) {
                                try { scaleAnimator = XposedHelpers.getObjectField(p.thisObject, "mQuickTileRowScaleAnimator"); }
                                catch (Throwable ignored) { }
                            }
                            if (scaleAnimator != null) fixedAnimators.put(scaleAnimator, 1);
                            if (ratioAnimator(p.thisObject)) animatorGeometry.put(p.thisObject, animationGeometry(p.thisObject));
                        }
                    };
            try {
                XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.OplusQSAnimator", pkg.classLoader,
                        "updateAnimators$1", animatorUpdate);
            } catch (Throwable modernAnimatorNameMissing) {
                XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.OplusQSAnimator", pkg.classLoader,
                        "updateAnimators", animatorUpdate);
            }

            XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.OplusQSAnimator", pkg.classLoader,
                    "setPosition", float.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            p.setObjectExtra("ratioPreviousPosition", XposedHelpers.getFloatField(p.thisObject, "mLastPosition"));
                        }

                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            float previous = (Float) p.getObjectExtra("ratioPreviousPosition");
                            float position = (Float) p.args[0];
                            if (previous >= 1f || position < 1f || !ratioAnimator(p.thisObject)) return;
                            View root = (View) XposedHelpers.getObjectField(p.thisObject, "mQsRootView");
                            root.postOnAnimation(MergedCardRatioHooks::refresh);
                        }
                    });
            XposedHelpers.findAndHookDeclaredMethod("com.oplus.systemui.qs.OplusQSAnimator", pkg.classLoader,
                    "onLayoutChange", View.class, int.class, int.class, int.class, int.class,
                    int.class, int.class, int.class, int.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (!ratioAnimator(p.thisObject)) return;
                            Object animator = p.thisObject;
                            p.setResult(null);
                            if (pendingAnimations.containsKey(animator)) return;
                            Long previous = animatorGeometry.get(animator);
                            if (!XposedHelpers.getBooleanField(animator, "mNeedsAnimatorUpdate")
                                    && previous != null && previous == animationGeometry(animator)) return;
                            WeakReference<Object> owner = new WeakReference<>(animator);
                            Runnable update = () -> {
                                Object current = owner.get();
                                if (current == null) return;
                                pendingAnimations.remove(current);
                                Long built = animatorGeometry.get(current);
                                boolean enabled = ratioAnimator(current);
                                if (!enabled || XposedHelpers.getBooleanField(current, "mNeedsAnimatorUpdate")
                                        || built == null || built != animationGeometry(current))
                                    ((Runnable) XposedHelpers.getObjectField(current, "mUpdateAnimators")).run();
                            };
                            pendingAnimations.put(animator, update);
                            ((View) XposedHelpers.getObjectField(animator, "mQsRootView")).postOnAnimation(update);
                        }
                    });
            XposedHelpers.findAndHookDeclaredMethod("com.android.systemui.qs.TouchAnimator", pkg.classLoader,
                    "setPosition", float.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            Integer kind = fixedAnimators.get(p.thisObject);
                            if (kind == null) return;
                            Object[] targets = (Object[]) XposedHelpers.getObjectField(p.thisObject, "mTargets");
                            boolean adjusted = false;
                            for (Object target : targets) if (target instanceof View view && MergedCardRatioHooks.ratioEnabled(view)) {
                                adjusted = true;
                                if (kind == 0) view.setTranslationX(0f);
                                else { view.setScaleX(1f); view.setScaleY(1f); }
                            }
                            if (adjusted) p.setResult(null);
                        }
                    });
            // 展开动画的 squish 路径直接使用 getColumnStart，必须与正常布局使用同一栏间距。
            XC_MethodHook columnStart = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    ViewGroup root = (ViewGroup) p.thisObject;
                    if (!enabled(root)) return;
                    int col = (Integer) p.args[0];
                    p.setResult(columnLeft(root, col));
                }
            };
            XposedHelpers.findAndHookDeclaredMethod(tileClass, "getColumnStart", int.class, columnStart);
            XposedHelpers.findAndHookDeclaredMethod(headerClass, "getColumnStart", int.class, columnStart);
            XC_MethodHook measure = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (!enabled((View) p.thisObject)) {
                        restore((ViewGroup) p.thisObject);
                        return;
                    }
                    ViewGroup root = (ViewGroup) p.thisObject;
                    int width = View.MeasureSpec.getSize((Integer) p.args[0]);
                    configure(root, width);
                    int columns = columns(root);
                    int rows = headerClass.isInstance(root) ? 1 : integer(root, "mRows");
                    if (!headerClass.isInstance(root) && !pagedPages.containsKey(root)
                            && View.MeasureSpec.getMode((Integer) p.args[1]) == View.MeasureSpec.UNSPECIFIED) {
                        rows = (root.getChildCount() + columns - 1) / columns;
                        XposedHelpers.setIntField(root, "mRows", rows);
                    }
                    int size = integer(root, "mCellWidth");
                    int spec = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY);
                    boolean header = headerClass.isInstance(root) || MergedLandscapeHooks.iconOnly(root);
                    int rowHeight = header ? size : integer(root, "mCellHeight");
                    // 行距只依据名称第一行；磁贴自身仍可容纳两行内容，避免裁切文字。
                    int tileHeight = header ? size : size + labelHeight(root, 2);
                    int heightSpec = View.MeasureSpec.makeMeasureSpec(tileHeight, View.MeasureSpec.EXACTLY);
                    Original original = hosts.get(root);
                    boolean reorder = original.accessibilityHash != original.contentHash;
                    View previous = root;
                    for (int i = 0; i < root.getChildCount(); i++) {
                        View tile = root.getChildAt(i);
                        if (tile.getVisibility() == View.GONE) continue;
                        if (!header) widenLabel(root, tile, size);
                        MergedCardRatioHooks.syncTileIcon(tile);
                        tile.measure(spec, heightSpec);
                        if (reorder) previous = (View) XposedHelpers.callMethod(tile, "updateAccessibilityOrder", previous);
                    }
                    original.accessibilityHash = original.contentHash;
                    int gap = integer(root, "mCellMarginVertical");
                    int height = rows > 0 ? (rows - 1) * (rowHeight + gap) + tileHeight : 0;
                    XposedHelpers.callMethod(root, "setMeasuredDimension", new Class<?>[]{int.class, int.class}, width, height);
                    p.setResult(null);
                }
            };
            XposedHelpers.findAndHookDeclaredMethod(tileClass, "onMeasure", int.class, int.class, measure);
            XposedHelpers.findAndHookDeclaredMethod(headerClass, "onMeasure", int.class, int.class, measure);
            XposedHelpers.findAndHookDeclaredMethod(tileClass, "getCellHeight", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    ViewGroup root = (ViewGroup) p.thisObject;
                    if (!enabled(root)) return;
                    // 分页器测量前已经按本轮宽度配置行高；不得再用上一轮 measuredWidth 回写。
                    if (hosts.containsKey(root)) {
                        p.setResult(integer(root, "mCellHeight"));
                        return;
                    }
                    int width = root.getMeasuredWidth();
                    if (width <= 0 && root.getParent() instanceof View parent) width = parent.getMeasuredWidth();
                    if (width <= 0) return;
                    configure(root, width);
                    p.setResult(integer(root, "mCellHeight"));
                }
            });
            // 分页器在测量磁贴前决定每页行数，先更新高度，避免使用上一帧的高度上限。
            Class<?> paged = QsClassCompat.find("com.android.systemui.qs.PagedTileLayout", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod(paged, "onMeasure", int.class, int.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (!MergedCardRatioHooks.ratioEnabled((View) p.thisObject) && !fourColumns()) return;
                    Object pages = XposedHelpers.getObjectField(p.thisObject, "mPages");
                    if (pages instanceof Iterable<?> list) for (Object page : list)
                        if (page instanceof ViewGroup root && isGrid(root)) {
                            columnHosts.put(root, true);
                            pagedPages.put(root, true);
                            if (fourColumns()) XposedHelpers.setIntField(root, "mColumns", forcedColumns(root));
                            if (enabled(root)) {
                                View pager = (View) p.thisObject;
                                int width = View.MeasureSpec.getSize((Integer) p.args[0]) - pager.getPaddingLeft() - pager.getPaddingRight();
                                configure(root, width);
                            }
                        }
                }
            });
            XC_MethodHook layout = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    ViewGroup root = (ViewGroup) p.thisObject;
                    if (!enabled(root)) return;
                    // 接管普通网格布局，避免系统布局后再移动一次所有磁贴。
                    layoutGrid(root);
                    p.setResult(null);
                }
            };
            XposedHelpers.findAndHookDeclaredMethod(tileClass, "onLayout", boolean.class, int.class, int.class, int.class, int.class, layout);
            XposedHelpers.findAndHookDeclaredMethod(headerClass, "onLayout", boolean.class, int.class, int.class, int.class, int.class, layout);
            XC_MethodHook resources = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) { restore((ViewGroup) p.thisObject); }
            };
            XposedHelpers.findAndHookDeclaredMethod(tileClass, "updateResources", resources);
            XposedHelpers.findAndHookDeclaredMethod(headerClass, "updateResources", resources);
        } catch (Throwable t) { log("merged tile grid hook failed: " + t); }
    }

    private static void hookCustomizerMinimum(XC_LoadPackage.LoadPackageParam pkg) {
        try {
            customizerClass = XposedHelpers.findClass("com.oplus.systemui.qs.customize.OplusQSCustomizer", pkg.classLoader);
            Class<?> editType = XposedHelpers.findClass("com.oplus.systemui.qs.base.customizer.IQSCustomizer$EditType", pkg.classLoader);
            XposedHelpers.findAndHookDeclaredMethod(customizerClass, "-$$Nest$mhandleCheckMinCount",
                    customizerClass, editType, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            if (!Boolean.TRUE.equals(p.getResult())) return;
                            View customizer = (View) p.args[0];
                            if (!sixColumnEditor(customizer)
                                    || editableTileCount(customizer) <= SIX_COLUMN_MIN_TILES - HIGHLIGHT_TILE_COUNT) return;
                            TextView more = (TextView) XposedHelpers.getObjectField(customizer, "mMoreFunctionLabel");
                            int moreId = customizer.getResources().getIdentifier("qs_customizer_more_tiles", "string", "com.android.systemui");
                            if (more != null && moreId != 0) more.setText(moreId);
                            TextView hint = (TextView) XposedHelpers.getObjectField(customizer, "mLimitNumberHint");
                            if (hint != null) hint.setVisibility(View.INVISIBLE);
                            p.setResult(false);
                        }
                    });
            XposedHelpers.findAndHookDeclaredMethod(customizerClass, "showMinCountHint", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) return;
                    View customizer = (View) p.thisObject;
                    TextView hint = (TextView) XposedHelpers.getObjectField(customizer, "mLimitNumberHint");
                    if (hint == null) return;
                    if (!customizerHints.containsKey(customizer)) customizerHints.put(customizer, hint.getText());
                    if (sixColumnEditor(customizer)) {
                        int id = customizer.getResources().getIdentifier("oplus_qs_edit_remove_disabled_at_least", "string", "com.android.systemui");
                        if (id != 0) hint.setText(customizer.getResources().getString(id, SIX_COLUMN_MIN_TILES));
                        hint.setVisibility(editableTileCount(customizer) <= SIX_COLUMN_MIN_TILES - HIGHLIGHT_TILE_COUNT
                                ? View.VISIBLE : View.INVISIBLE);
                    } else {
                        hint.setText(customizerHints.get(customizer));
                    }
                }
            });
        } catch (Throwable t) { log("merged tile editor minimum hook failed: " + t); }
    }

    private static boolean sixColumnEditor(View customizer) {
        return fourColumns() && forcedColumns(customizer) == 6;
    }

    private static int editableTileCount(View customizer) {
        Object adapter = XposedHelpers.getObjectField(customizer, "mTileAdapterTop");
        int count = (Integer) XposedHelpers.callMethod(adapter, "getItemCount");
        // The top adapter excludes the two highlight tiles and may end with an empty drag slot.
        if (count > 0) {
            Object last = XposedHelpers.callMethod(adapter, "getTile", count - 1);
            if (XposedHelpers.callMethod(last, "getSpec") == null) count--;
        }
        return count;
    }

    private static long viewGeometry(long hash, View view) {
        if (view == null) return hash * 31;
        hash = hash * 31 + System.identityHashCode(view);
        hash = hash * 31 + System.identityHashCode(view.getParent());
        boolean tile = view.getParent() instanceof View parent && isGrid(parent);
        hash = hash * 31 + view.getLeft();
        // squish 动画会改变磁贴的行位置，这属于动画进度，不是动画端点改变。
        hash = hash * 31 + (tile ? 0 : view.getTop());
        hash = hash * 31 + view.getMeasuredWidth(); hash = hash * 31 + view.getMeasuredHeight();
        return hash * 31 + view.getVisibility();
    }
    private static long animationGeometry(Object animator) {
        View root = (View) XposedHelpers.getObjectField(animator, "mQsRootView");
        long hash = root.getMeasuredWidth();
        hash = hash * 31 + root.getResources().getConfiguration().densityDpi;
        hash = hash * 31 + Float.floatToIntBits(root.getResources().getConfiguration().fontScale);
        hash = viewGeometry(hash, (View) XposedHelpers.getObjectField(animator, "mQuickQsPanel"));
        hash = viewGeometry(hash, (View) XposedHelpers.getObjectField(animator, "mQsPanel"));
        ViewGroup pager = (ViewGroup) XposedHelpers.getObjectField(animator, "mPagedLayout");
        if (pager != null) {
            Object pages = XposedHelpers.getObjectField(pager, "mPages");
            if (pages instanceof Iterable<?> list) for (Object page : list) if (page instanceof ViewGroup grid) {
                hash = viewGeometry(hash, grid);
                hash = hash * 31 + integer(grid, "mRows"); hash = hash * 31 + integer(grid, "mColumns");
                hash = hash * 31 + integer(grid, "mCellHeight"); hash = hash * 31 + integer(grid, "mCellMarginVertical");
                for (int i = 0; i < grid.getChildCount(); i++) hash = viewGeometry(hash, grid.getChildAt(i));
            }
        }
        Object views = XposedHelpers.getObjectField(animator, "mAllViews");
        if (views instanceof Iterable<?> list) for (Object value : list)
            if (value instanceof View view) hash = viewGeometry(hash, view);
        return hash;
    }

    private static void layoutGrid(ViewGroup root) {
        configure(root, root.getMeasuredWidth());
        int columns = columns(root), size = integer(root, "mCellWidth");
        int gap = integer(root, "mCellMarginHorizontal");
        boolean rtl = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        float squish = (headerClass.isInstance(root) || MergedLandscapeHooks.iconOnly(root)) ? 1f : XposedHelpers.getFloatField(root, "mSquishinessFraction") * .9f + .1f;
        int count = Math.min(root.getChildCount(), headerClass.isInstance(root) ? columns : integer(root, "mRows") * columns);
        for (int i = 0; i < count; i++) {
            View tile = root.getChildAt(i);
            int col = i % columns;
            if (rtl) col = columns - 1 - col;
            int left = columnLeft(root, col);
            int top = Math.round((i / columns) * (integer(root, "mCellHeight") * squish + gap));
            tile.layout(left, top, left + size, top + tile.getMeasuredHeight());
            XposedHelpers.callMethod(tile, "setPosition", i);
        }
        MergedCardRatioHooks.refreshPaths(root);
    }

    private static boolean ratioAnimator(Object animator) {
        return MergedCardRatioHooks.ratioEnabled((View) XposedHelpers.getObjectField(animator, "mQsRootView"));
    }

    private static boolean enabled(View view) {
        return MergedCardRatioHooks.ratioEnabled(view) && isGrid(view);
    }
    private static boolean isGrid(View view) {
        if (tileClass == null || !tileClass.isInstance(view)) return false;
        return QsClassCompat.matches(view.getClass(), "com.android.systemui.qs.TileLayout")
                || QsClassCompat.matches(view.getClass(), "com.android.systemui.qs.SideLabelTileLayout")
                || (headerClass != null && headerClass.isInstance(view));
    }
    static ViewGroup root(View view) {
        View ancestor = view;
        while (ancestor != null) {
            if (isGrid(ancestor)) return (ViewGroup) ancestor;
            ancestor = ancestor.getParent() instanceof View parent ? parent : null;
        }
        return null;
    }
    static int contentWidth(ViewGroup root) {
        Original original = hosts.get(root);
        return original != null ? original.contentWidth : 0;
    }

    static void onCardScaleChanged(ViewGroup cards) {
        if (cards == null) return;
        View windowRoot = cards.getRootView();
        for (ViewGroup grid : new ArrayList<>(hosts.keySet())) {
            if (grid == null || grid.getRootView() != windowRoot) continue;
            MergedCardRatioHooks.invalidateGeometry(grid);
            grid.post(() -> {
                if (!grid.isAttachedToWindow()) return;
                MergedCardRatioHooks.invalidateGeometry(grid);
                grid.requestLayout();
            });
        }
    }
    static Float surfaceScale(View view) {
        ViewGroup root = root(view);
        Original original = hosts.get(root);
        if (original == null) return null;
        int resource = root.getResources().getIdentifier(headerClass.isInstance(root)
                ? "qs_quick_qs_tile_size" : "qs_quick_tile_size", "dimen", "com.android.systemui");
        // 每次从当前配置读取固定直径，避免 DPI 改变后仍使用缓存的旧像素值。
        float reference = resource != 0 ? root.getResources().getDimensionPixelSize(resource)
                : original.reference * root.getResources().getDisplayMetrics().density / original.density;
        int width = integer(root, "mCellWidth");
        return reference > 0 && width > 0 ? width / reference : null;
    }
    private static int integer(Object view, String field) { return XposedHelpers.getIntField(view, field); }
    private static boolean fourColumns() {
        return !Boolean.TRUE.equals(restoringColumns.get()) && readBool(KEY_QS_MERGED_FOUR_COLUMNS, false);
    }
    private static boolean forceColumns(View view) {
        return !Boolean.TRUE.equals(restoringColumns.get())
                && (fourColumns() || MergedSplitShadeHooks.enabled(view.getResources()));
    }
    private static int forcedColumns(View view) {
        if (MergedSplitShadeHooks.enabled(view.getResources())) return 4;
        return view.getResources().getConfiguration().smallestScreenWidthDp >= 600 ? 6 : 4;
    }
    private static int columns(ViewGroup root) {
        return forceColumns(root) ? forcedColumns(root) : Math.max(1, integer(root, "mColumns"));
    }
    // 与系统收起布局相同，按固定直径决定可见数量；展开列数不参与磁贴直径计算。
    private static int collapsedColumns(ViewGroup root, int available) {
        if (forceColumns(root)) return forcedColumns(root);
        android.content.res.Resources resources = MergedLandscapeHooks.resources(root);
        int sizeId = resources.getIdentifier("qs_quick_qs_tile_size", "dimen", "com.android.systemui");
        int paddingId = resources.getIdentifier("op_qs_quick_tile_padding", "dimen", "com.android.systemui");
        int maxId = resources.getIdentifier("quick_qs_panel_max_tiles", "integer", "com.android.systemui");
        int diameter = sizeId == 0 ? 0 : resources.getDimensionPixelSize(sizeId);
        int padding = paddingId == 0 ? 0 : resources.getDimensionPixelSize(paddingId);
        int records = headerClass.isInstance(root) ? root.getChildCount()
                : (maxId == 0 ? 5 : resources.getInteger(maxId)) + 2;
        return Math.max(1, Math.min(records, diameter <= 0 ? records : Math.max(1, available - 2 * padding) / diameter));
    }
    private static int columnLeft(ViewGroup root, int col) {
        Original original = hosts.get(root);
        if (original == null || headerClass.isInstance(root))
            return root.getPaddingStart() + col * (integer(root, "mCellWidth") + integer(root, "mCellMarginHorizontal"));
        // 左右边界各外扩半个栏间距，再按栏位均分并居中；直径保持收起态尺寸。
        int count = columns(root);
        float gap = integer(root, "mCellMarginHorizontal");
        float pitch = (original.contentWidth + gap) / count;
        return root.getPaddingStart() + Math.round(-gap / 2f + (col + .5f) * pitch
                - integer(root, "mCellWidth") / 2f);
    }
    private static void widenLabel(ViewGroup root, View tile, int diameter) {
        Object value = XposedHelpers.callMethod(tile, "getLabel");
        if (!(value instanceof TextView text)) return;
        View container = (View) XposedHelpers.getObjectField(tile, "mLabelContainer");
        View indicator = (View) XposedHelpers.getObjectField(tile, "mExpandIndicator");
        View group = (View) XposedHelpers.getObjectField(tile, "mLabelGroup");
        float density = root.getResources().getDisplayMetrics().density;
        float scale = MergedCardRatioHooks.contentScale(root);
        int arrow = indicator.getLayoutParams().width;
        int arrowMargin = indicator.getLayoutParams() instanceof ViewGroup.MarginLayoutParams margins
                ? margins.getMarginStart() + margins.getMarginEnd() : 0;
        int required = (int) Math.ceil(text.getPaint().measureText("移动网络"))
                + Math.max(0, arrow) + arrowMargin + group.getPaddingLeft() + group.getPaddingRight()
                + text.getPaddingLeft() + text.getPaddingRight();
        int count = columns(root);
        Original original = hosts.get(root);
        int pitch = Math.round((original.contentWidth + integer(root, "mCellMarginHorizontal")) / (float) count);
        int width = Math.min(Math.max(diameter + Math.round(4f * density), required),
                Math.max(diameter, pitch - Math.round(2f * density * scale)));
        ViewGroup.LayoutParams lp = container.getLayoutParams();
        if (lp.width != width) { lp.width = width; container.setLayoutParams(lp); }
    }

    private static void configure(ViewGroup root, int width) {
        if (width <= 0) return;
        if (!hosts.containsKey(root)) hosts.put(root, new Original(root));
        if (!headerClass.isInstance(root)) {
            // QQSPanel 原生有侧边距，展开 QSPanel 没有；在分页内部补上同样的边界。
            int id = root.getResources().getIdentifier("qs_header_panel_side_padding", "dimen", "com.android.systemui");
            if (id != 0) {
                int side = root.getResources().getDimensionPixelSize(id);
                View ancestor = root.getParent() instanceof View parent ? parent : null;
                while (ancestor != null) {
                    if (QsClassCompat.matches(ancestor.getClass(), "com.android.systemui.qs.QSPanel")) {
                        side = Math.max(0, side - ancestor.getPaddingLeft()); break;
                    }
                    ancestor = ancestor.getParent() instanceof View parent ? parent : null;
                }
                if (root.getPaddingLeft() != side || root.getPaddingRight() != side)
                    root.setPadding(side, root.getPaddingTop(), side, root.getPaddingBottom());
            }
        }
        int available = Math.max(1, width - root.getPaddingLeft() - root.getPaddingRight());
        Original original = hosts.get(root);
        original.contentWidth = available;
        int gap = Math.round(available * MergedCardRatioHooks.gapFraction(root));
        int diameterWidth = available;
        int diameterColumns = collapsedColumns(root, available);

        if (!headerClass.isInstance(root)) {
            for (ViewGroup quick : hosts.keySet()) {
                if (quick != null && headerClass.isInstance(quick) && quick.getRootView() == root.getRootView()) {
                    Original baseline = hosts.get(quick);
                    if (baseline != null && baseline.configuredWidth > 0
                            && baseline.configuredDensity == root.getResources().getDisplayMetrics().density) {
                        diameterWidth = baseline.contentWidth;
                        diameterColumns = columns(quick);
                        break;
                    }
                }
            }
        }
        if (headerClass.isInstance(root)) {
            XposedHelpers.setIntField(root, "mColumns", diameterColumns);
            XposedHelpers.setIntField(root, "mPaddingAdjust", 0);
            for (int i = 0; i < root.getChildCount(); i++)
                root.getChildAt(i).setVisibility(i < diameterColumns ? View.VISIBLE : View.GONE);
        }
        if (MergedLandscapeHooks.enabled(root) && !headerClass.isInstance(root)) {
            for (int i = 0; i < root.getChildCount(); i++) MergedLandscapeHooks.updateTileLayout(root.getChildAt(i));
        }
        int count = columns(root);
        int diameterGap = Math.round(diameterWidth * MergedCardRatioHooks.gapFraction(root));
        int size = Math.max(1, (diameterWidth - (diameterColumns - 1) * diameterGap) / diameterColumns);
        float scale = MergedCardRatioHooks.contentScale(root);
        float density = root.getResources().getDisplayMetrics().density;
        float fontScale = root.getResources().getConfiguration().fontScale;
        long content = 1;
        for (int i = 0; i < root.getChildCount(); i++) {
            View tile = root.getChildAt(i);
            content = content * 31 + System.identityHashCode(tile);
            content = content * 31 + tile.getVisibility();
        }
        original.contentHash = content;
        boolean compact = MergedLandscapeHooks.iconOnly(root);
        if (original.configuredCompact == compact && original.configuredWidth == available && original.configuredColumns == count
                && original.configuredGap == gap && original.configuredScale == scale
                && original.configuredDensity == density && original.configuredFontScale == fontScale
                && original.configuredContent == content && integer(root, "mCellWidth") == size
                && integer(root, "mCellHeight") == original.rowHeight
                && integer(root, "mCellMarginHorizontal") == gap && integer(root, "mCellMarginVertical") == gap) {
            // Native updateIconResource can reset tile surfaces without changing
            // any grid metrics. It invalidates the separate geometry cache;
            // consume that invalidation even when the grid itself is unchanged.
            MergedCardRatioHooks.applyGridGeometry(root);
            return;
        }
        XposedHelpers.setIntField(root, "mCellWidth", size);
        MergedCardRatioHooks.applyGridGeometry(root);
        int rowHeight = size + ((headerClass.isInstance(root) || compact) ? 0 : labelHeight(root, 1));
        XposedHelpers.setIntField(root, "mCellHeight", rowHeight);
        XposedHelpers.setIntField(root, "mResourceCellHeight", rowHeight);
        XposedHelpers.setIntField(root, "mEstimatedCellHeight", rowHeight);
        XposedHelpers.setIntField(root, "mCellMarginHorizontal", gap);
        XposedHelpers.setIntField(root, "mCellMarginVertical", gap);
        XposedHelpers.setIntField(root, "mSidePadding", 0);
        original.configuredWidth = available; original.configuredColumns = count; original.configuredGap = gap;
        original.configuredScale = scale; original.configuredDensity = density; original.configuredFontScale = fontScale;
        original.configuredContent = content; original.rowHeight = rowHeight;
        original.configuredCompact = compact;
    }

    private static int labelHeight(ViewGroup root, int lines) {
        float scale = MergedCardRatioHooks.contentScale(root);
        float density = root.getResources().getDisplayMetrics().density;
        int lineHeight = 0;
        // 行距使用第一行，文字测量保留两行；均由字体指标决定，不随文本内容反馈变化。
        for (int i = 0; i < root.getChildCount(); i++) {
            Object label = XposedHelpers.callMethod(root.getChildAt(i), "getLabel");
            if (label instanceof TextView text) { lineHeight = text.getLineHeight(); break; }
        }
        if (lineHeight <= 0) {
            int id = root.getResources().getIdentifier("oplus_qs_tile_text_size", "dimen", "com.android.systemui");
            Paint paint = new Paint();
            paint.setTextSize((id != 0 ? root.getResources().getDimension(id) : 10f * density) * scale);
            Paint.FontMetricsInt metrics = paint.getFontMetricsInt();
            lineHeight = metrics.descent - metrics.ascent;
        }
        return Math.max(1, lineHeight) * lines + Math.max(0, Math.round(2f * density * scale)) + Math.round(8f * density);
    }
    private static void restore(ViewGroup root) {
        Original original = hosts.remove(root);
        if (original == null) return;
        MergedCardRatioHooks.restoreGridGeometry(root);
        for (int i = 0; i < FIELDS.length; i++) XposedHelpers.setIntField(root, FIELDS[i], original.values[i]);
        root.setPaddingRelative(original.paddingStart, root.getPaddingTop(), original.paddingEnd, root.getPaddingBottom());
        root.requestLayout();
    }
    static void refresh() {
        for (View customizer : new ArrayList<>(customizerHints.keySet())) if (customizer != null)
            XposedHelpers.callMethod(customizer, "showMinCountHint");
        for (View panel : new ArrayList<>(panelClips.keySet())) if (panel != null) {
            PanelClip clip = panelClips.get(panel);
            clip.updateListener(panel);
            panel.setClipBounds(clip.nativeBounds == null ? null : panelBounds(panel, clip));
        }
        boolean four = fourColumns(), ratio = readBool(KEY_QS_MERGED_CARD_RATIO, false);
        boolean swap = readBool(KEY_QS_MERGED_LANDSCAPE_SWAP, false);
        if (lastFourColumns == null || lastFourColumns != four || lastRatio == null || lastRatio != ratio
                || lastLandscapeSwap == null || lastLandscapeSwap != swap) {
            lastFourColumns = four; lastRatio = ratio; lastLandscapeSwap = swap;
            for (Object controller : new ArrayList<>(quickControllers.keySet())) if (controller != null)
                XposedHelpers.callMethod(controller, "setTiles");
            for (ViewGroup root : new ArrayList<>(columnHosts.keySet())) if (root != null) {
                XposedHelpers.callMethod(root, "updateResources");
                if (root.getParent() instanceof View parent) {
                    if (QsClassCompat.matches(parent.getClass(), "com.android.systemui.qs.PagedTileLayout"))
                        XposedHelpers.setBooleanField(parent, "mDistributeTiles", true);
                    parent.requestLayout();
                }
                root.requestLayout();
            }
        }
        for (ViewGroup root : new ArrayList<>(hosts.keySet())) if (root != null) {
            MergedCardRatioHooks.invalidateGeometry(root);
            if (!MergedCardRatioHooks.ratioEnabled(root)) restore(root);
            root.requestLayout();
        }
    }
    static ArrayList<Object> capture() {
        ArrayList<Object> result = new ArrayList<>(hosts.keySet());
        result.addAll(columnHosts.keySet()); result.addAll(quickControllers.keySet());
        result.addAll(customizerHints.keySet());
        for (View panel : new ArrayList<>(panelClips.keySet())) if (panel != null) {
            Rect bounds = panelClips.get(panel).nativeBounds;
            result.add(new Object[]{panel, bounds == null ? null : new Rect(bounds)});
        }
        return result;
    }
    static void restoreHosts(Iterable<?> views) {
        for (Object view : views) {
            if (view instanceof Object[] record && record.length == 2 && record[0] instanceof View panel) {
                PanelClip clip = new PanelClip(panel);
                clip.nativeBounds = record[1] instanceof Rect bounds ? new Rect(bounds) : null;
                panelClips.put(panel, clip);
                clip.updateListener(panel);
                continue;
            }
            if (customizerClass != null && customizerClass.isInstance(view)) {
                XposedHelpers.callMethod(view, "showMinCountHint");
                continue;
            }
            if (quickControllerClass.isInstance(view)) quickControllers.put(view, true);
            if (!(view instanceof ViewGroup root) || !isGrid(root)) continue;
            columnHosts.put(root, true);
            if (!hosts.containsKey(root)) hosts.put(root, new Original(root));
            root.requestLayout();
        }
    }
    static void cleanup() {
        for (View panel : new ArrayList<>(panelClips.keySet())) if (panel != null) {
            PanelClip clip = panelClips.get(panel);
            if (clip.listening && panel.getViewTreeObserver().isAlive()) panel.getViewTreeObserver().removeOnPreDrawListener(clip.listener);
            panel.setClipBounds(clip.nativeBounds);
        }
        panelClips.clear();
        for (Object animator : new ArrayList<>(pendingAnimations.keySet())) {
            Runnable callback = pendingAnimations.get(animator);
            if (animator != null && callback != null)
                ((View) XposedHelpers.getObjectField(animator, "mQsRootView")).removeCallbacks(callback);
        }
        pendingAnimations.clear();
        for (ViewGroup root : new ArrayList<>(hosts.keySet())) if (root != null) restore(root);
        restoringColumns.set(true);
        try {
            for (View customizer : new ArrayList<>(customizerHints.keySet())) if (customizer != null) {
                TextView hint = (TextView) XposedHelpers.getObjectField(customizer, "mLimitNumberHint");
                if (hint != null) hint.setText(customizerHints.get(customizer));
                XposedHelpers.callMethod(customizer, "showMinCountHint");
            }
            customizerHints.clear();
            for (ViewGroup root : new ArrayList<>(columnHosts.keySet())) if (root != null) XposedHelpers.callMethod(root, "updateResources");
            for (Object controller : new ArrayList<>(quickControllers.keySet())) if (controller != null) XposedHelpers.callMethod(controller, "setTiles");
        } finally { restoringColumns.remove(); }
        hosts.clear(); pagedPages.clear(); columnHosts.clear(); quickControllers.clear(); fixedAnimators.clear(); animatorGeometry.clear(); lastFourColumns = null; lastRatio = null;
    }
    private static Rect updatePanelClip(View panel, Rect nativeBounds) {
        PanelClip clip = panelClips.get(panel);
        if (clip == null) {
            clip = new PanelClip(panel);
            panelClips.put(panel, clip);
        }
        if (nativeBounds == null) clip.nativeBounds = null;
        else if (clip.nativeBounds == null) clip.nativeBounds = new Rect(nativeBounds);
        else clip.nativeBounds.set(nativeBounds);
        clip.updateListener(panel);
        return nativeBounds == null ? null : panelBounds(panel, clip);
    }

    private static void hookLegacyPanelClip(XC_LoadPackage.LoadPackageParam pkg) {
        if (android.os.Build.VERSION.SDK_INT != 35) return;
        try {
            Class<?> controller = XposedHelpers.findClass("com.oplus.systemui.qs.OplusQSPanelContainerController", pkg.classLoader);
            XC_MethodHook update = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) return;
                    View container = (View) XposedHelpers.getObjectField(p.thisObject, "mView");
                    View panel = (View) XposedHelpers.getObjectField(container, "mQSPanel");
                    if (panel == null) return;
                    // updateQSBounds is a tiny setter and may be inlined into
                    // this old controller. Read its original expansion bounds
                    // after native layout, without changing expansion geometry.
                    float expansion = XposedHelpers.getFloatField(p.thisObject, "mExpansion");
                    Rect nativeBounds = expansion >= 1f ? null
                            : (Rect) XposedHelpers.getObjectField(p.thisObject, "mQsBounds");
                    Rect desired = updatePanelClip(panel, nativeBounds);
                    Rect current = panel.getClipBounds();
                    if (!java.util.Objects.equals(current, desired)) panel.setClipBounds(desired);
                }
            };
            XposedHelpers.findAndHookDeclaredMethod(controller, "updateQsBounds$1", update);
            XposedHelpers.findAndHookDeclaredMethod(controller, "setExpansion", float.class, update);
        } catch (Throwable error) { log("legacy QS panel clipping hook unavailable: " + error); }
    }

    private static Rect panelBounds(View panel, PanelClip clip) {
        clip.bounds.set(clip.nativeBounds);
        if (!readBool(KEY_QS_MERGED_TILE_CLIP_ANIMATION, false)) return clip.bounds;
        View scrim = clip.scrim == null ? null : clip.scrim.get();
        if (scrim == null || scrim.getRootView() != panel.getRootView()) {
            scrim = panel.getRootView().findViewById(clip.scrimId);
            clip.scrim = new WeakReference<>(scrim);
        }
        if (scrim == null) return clip.bounds;
        Rect drawableBounds = (Rect) XposedHelpers.callMethod(scrim, "getDrawableBounds");
        if (drawableBounds == null || drawableBounds.isEmpty() || panel.getScaleY() <= 0f) return clip.bounds;
        scrim.getLocationInWindow(clip.scrimLocation);
        panel.getLocationInWindow(clip.panelLocation);

        int bottom = Math.round((clip.scrimLocation[1] + drawableBounds.top + clip.handleGap
                - clip.panelLocation[1]) / panel.getScaleY());
        if (bottom > clip.bounds.bottom) clip.bounds.bottom = bottom;
        return clip.bounds;
    }
    private static final class PanelClip {
        Rect nativeBounds;
        final Rect bounds = new Rect(), currentBounds = new Rect();
        final int[] scrimLocation = new int[2], panelLocation = new int[2];
        final int scrimId, handleGap;
        WeakReference<View> scrim;
        boolean listening;
        final ViewTreeObserver.OnPreDrawListener listener;
        void updateListener(View panel) {
            boolean enabled = nativeBounds != null && readBool(KEY_QS_MERGED_TILE_CLIP_ANIMATION, false);
            ViewTreeObserver observer = panel.getViewTreeObserver();
            if (!observer.isAlive() || enabled == listening) return;
            if (enabled) observer.addOnPreDrawListener(listener);
            else observer.removeOnPreDrawListener(listener);
            listening = enabled;
        }
        PanelClip(View panel) {
            scrimId = panel.getResources().getIdentifier("scrim_notifications", "id", "com.android.systemui");
            int marginId = panel.getResources().getIdentifier("notification_scrim_handle_margin_top", "dimen", "com.android.systemui");
            handleGap = panel.getResources().getDimensionPixelSize(marginId)
                    - Math.round(2f * panel.getResources().getDisplayMetrics().density);
            WeakReference<View> owner = new WeakReference<>(panel);
            listener = () -> {
                View view = owner.get();
                if (view != null && nativeBounds != null) {
                    Rect desired = panelBounds(view, this);
                    if (!view.getClipBounds(currentBounds) || !currentBounds.equals(desired)) view.setClipBounds(desired);
                }
                return true;
            };
        }
    }
    private static final class Original {
        final int[] values = new int[FIELDS.length];
        final int reference, paddingStart, paddingEnd;
        final float density;
        int contentWidth, configuredWidth = -1, configuredColumns, configuredGap, rowHeight;
        float configuredScale, configuredDensity, configuredFontScale;
        boolean configuredCompact;
        long configuredContent, contentHash, accessibilityHash = Long.MIN_VALUE;
        Original(ViewGroup root) {
            density = root.getResources().getDisplayMetrics().density;
            paddingStart = root.getPaddingStart(); paddingEnd = root.getPaddingEnd();
            for (int i = 0; i < FIELDS.length; i++) values[i] = integer(root, FIELDS[i]);
            int resource = root.getResources().getIdentifier(headerClass.isInstance(root) ? "qs_quick_qs_tile_size" : "qs_quick_tile_size", "dimen", "com.android.systemui");
            reference = resource != 0 ? root.getResources().getDimensionPixelSize(resource) : Math.max(values[2], values[3]);
        }
    }
}
