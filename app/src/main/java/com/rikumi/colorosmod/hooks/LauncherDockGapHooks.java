package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.graphics.Rect;
import com.rikumi.colorosmod.xposed.*;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

final class LauncherDockGapHooks {
    private static final ThreadLocal<Boolean> IN_BASELINE = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<int[]> BASELINE_PADDING = new ThreadLocal<>();

    private LauncherDockGapHooks() {}

    static void hook(ClassLoader loader, float density) throws ReflectiveOperationException {
        // Resolve mixed parameter classes through the stable DeviceProfile fields.
        Class<?> profile = XposedHelpers.findClass("com.android.launcher3.DeviceProfile", loader);
        Class<?> workspace = profile.getDeclaredField("mWorkspaceParam").getType();
        Class<?> hotseat = profile.getDeclaredField("mHotseatParam").getType();
        Class<?> indicator = profile.getDeclaredField("mPageIndicatorParam").getType();
        Class<?> cells = profile.getDeclaredField("mCellLayoutParam").getType();

        Method workspaceUpdate = findUniqueVoidMethod(workspace, hotseat, indicator, cells);
        if (workspaceUpdate == null) throw new NoSuchMethodException("workspace update");

        // WorkspaceParam.b holds its ViewParam padding; d caches bottom padding.
        Field padding = workspace.getDeclaredField("b");
        Field rect = findRectField(padding.getType());
        Field bottom = workspace.getDeclaredField("d");
        // ColorOS 17.0.1/17.0.2 declares the padding slot as Object and stores a Rect.
        if (rect == null || !rect.getType().isAssignableFrom(Rect.class) || bottom.getType() != int.class)
            throw new NoSuchFieldException("workspace padding contract");
        final Field rectField = rect;
        padding.setAccessible(true); rectField.setAccessible(true); bottom.setAccessible(true);

        final Field workspaceField = profile.getDeclaredField("mWorkspaceParam");
        final Field hotseatField = profile.getDeclaredField("mHotseatParam");
        final Field indicatorField = profile.getDeclaredField("mPageIndicatorParam");
        final Field cellsField = profile.getDeclaredField("mCellLayoutParam");
        workspaceField.setAccessible(true);
        hotseatField.setAccessible(true);
        indicatorField.setAccessible(true);
        cellsField.setAccessible(true);

        // CellLayoutParam: resolve cellHeight getter/field so dock-gap reduction grows workspace
        // height and relaxes every row's cellHeight instead of merely shifting the page downward.
        Method cellsApplyCap = findUniqueVoidMethod(cells, hotseat, indicator);
        Method cellHeightGetter = findCellHeightMethod(cells);
        Method cellHeightStatic = findCellHeightStaticMethod(cells);
        Field cellHeightField = findCellHeightField(cells);
        final boolean rowExpandReady = cellsApplyCap != null && cellHeightGetter != null
                && cellHeightStatic != null && cellHeightField != null;
        if (rowExpandReady) {
            cellHeightField.setAccessible(true);
            cellHeightStatic.setAccessible(true);
            XposedBridge.hookMethod(cellHeightGetter, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || Boolean.TRUE.equals(IN_BASELINE.get())
                            || !readBool(KEY_INDICATOR_ENABLED, false)) return;
                    if (!(p.getResult() instanceof Integer baseHeight)) return;
                    int rows = (Integer) p.args[1];
                    int extra = extraRowHeight(requestedPx(density), rows);
                    if (extra > 0) p.setResult(baseHeight + extra);
                }
            });
            XposedBridge.deoptimize(cellHeightGetter);
            XposedBridge.deoptimize(cellsApplyCap);
            for (Method m : cells.getDeclaredMethods()) {
                if (m.getReturnType() == int.class && (m.getParameterCount() == 0
                        || (Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == cells))) {
                    XposedBridge.deoptimize(m);
                }
            }
            Class<?> cellLayoutClass = XposedHelpers.findClassIfExists(
                    "com.android.launcher3.CellLayout", loader);
            if (cellLayoutClass != null) {
                for (Method m : cellLayoutClass.getDeclaredMethods()) {
                    if (m.getName().equals("onMeasure")) XposedBridge.deoptimize(m);
                }
            }
        }

        final Method recalculate = workspaceUpdate;
        final Method applyCap = cellsApplyCap;
        final Method staticHeight = cellHeightStatic;
        final Field heightField = cellHeightField;

        XposedBridge.hookMethod(workspaceUpdate, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (!rowExpandReady || Boolean.TRUE.equals(IN_BASELINE.get())
                        || !readBool(KEY_INDICATOR_ENABLED, false)) return;
                int requested = requestedPx(density);
                if (requested <= 0) return;
                Object viewParam = padding.get(p.thisObject);
                if (viewParam == null || !(rectField.get(viewParam) instanceof Rect rectVal)) return;
                Object cellsObj = p.args[2];
                if (cellsObj == null) return;
                int expandedHeight = heightField.getInt(cellsObj);
                IN_BASELINE.set(Boolean.TRUE);
                int baseHeight;
                int origTop;
                int origBottom;
                try {
                    baseHeight = (Integer) staticHeight.invoke(null, cellsObj);
                    if (expandedHeight <= baseHeight) return;
                    heightField.setInt(cellsObj, baseHeight);
                    recalculate.invoke(p.thisObject, p.args[0], p.args[1], cellsObj);
                    origTop = rectVal.top;
                    origBottom = rectVal.bottom;
                } finally {
                    heightField.setInt(cellsObj, expandedHeight);
                    IN_BASELINE.set(Boolean.FALSE);
                }
                BASELINE_PADDING.set(new int[]{origTop, origBottom});
            }

            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                int[] baseline = BASELINE_PADDING.get();
                BASELINE_PADDING.remove();
                if (p.hasThrowable() || Boolean.TRUE.equals(IN_BASELINE.get())
                        || !readBool(KEY_INDICATOR_ENABLED, false)) return;
                Object viewParam = padding.get(p.thisObject);
                if (viewParam == null || !(rectField.get(viewParam) instanceof Rect value)) return;
                int requested = requestedPx(density);
                if (requested <= 0) return;
                if (baseline != null) {
                    int origTop = baseline[0];
                    int origBottom = baseline[1];
                    int added = (origTop + origBottom) - (value.top + value.bottom);
                    if (added > 0) {
                        applyExpandedPadding(value, origTop, origBottom, added);
                        bottom.setInt(p.thisObject, value.bottom);
                        return;
                    }
                }
                int delta = shift(value, requested, bottom.getInt(p.thisObject));
                bottom.setInt(p.thisObject, bottom.getInt(p.thisObject) - delta);
            }
        });

        XposedBridge.hookAllConstructors(profile, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (p.hasThrowable() || !readBool(KEY_INDICATOR_ENABLED, false)) return;
                Object wsObj = workspaceField.get(p.thisObject);
                Object hsObj = hotseatField.get(p.thisObject);
                Object indObj = indicatorField.get(p.thisObject);
                Object clObj = cellsField.get(p.thisObject);
                if (rowExpandReady && clObj != null && hsObj != null && indObj != null) {
                    int before = heightField.getInt(clObj);
                    int target = (Integer) staticHeight.invoke(null, clObj);
                    if (before != target) {
                        applyCap.invoke(clObj, hsObj, indObj);
                        if (heightField.getInt(clObj) != target) {
                            heightField.setInt(clObj, target);
                        }
                        syncAreaIconCellHeight(p.thisObject, heightField.getInt(clObj));
                    }
                }
                // AOT may have inlined the final update into the native constructor.
                // Recompute through the hooked method after all profile fields exist.
                if (wsObj != null && hsObj != null && indObj != null && clObj != null) {
                    recalculate.invoke(wsObj, hsObj, indObj, clObj);
                }
            }
        });
        XposedBridge.deoptimize(workspaceUpdate);
        // Native constructors/updateInsets directly call the final workspace method.
        for (Method method : profile.getDeclaredMethods())
            if (method.getName().equals("updateInsets")) XposedBridge.deoptimize(method);
        log("HOOK OK workspace layout (page-to-Dock gap, ColorOS 17, rowExpand=" + rowExpandReady + ")");
    }

    private static int requestedPx(float density) {
        return Math.round(Math.max(0, Math.min(32,
                readInt(KEY_INDICATOR_DP, INDICATOR_REDUCE_DP))) * density);
    }

    static int extraRowHeight(int requested, int rows) {
        if (requested <= 0 || rows <= 0) return 0;
        return Math.round((float) requested / rows);
    }

    static void applyExpandedPadding(Rect padding, int origTop, int origBottom, int added) {
        int targetTop = origTop;
        int targetBottom = origBottom - added;
        if (targetBottom < 0) {
            targetTop = Math.max(0, origTop + targetBottom);
            targetBottom = 0;
        }
        padding.top = targetTop;
        padding.bottom = targetBottom;
    }

    static int shift(Rect padding, int requested, int bottom) {
        int delta = Math.max(0, Math.min(requested, Math.min(padding.bottom, bottom)));
        padding.top += delta;
        padding.bottom -= delta;
        return delta;
    }

    private static void syncAreaIconCellHeight(Object deviceProfile, int newCellHeight) {
        try {
            Object areaParam = XposedHelpers.getObjectField(deviceProfile, "mAreaIconParam");
            if (areaParam == null) return;
            for (Field f : areaParam.getClass().getDeclaredFields()) {
                if (f.getType().getName().endsWith("SizeSpacingConfig")) {
                    f.setAccessible(true);
                    Object cfg = f.get(areaParam);
                    if (cfg == null) continue;
                    for (String name : new String[]{"mCellHeight", "cellHeight"}) {
                        try {
                            Field ch = cfg.getClass().getDeclaredField(name);
                            ch.setAccessible(true);
                            if (ch.getType() == float.class) ch.setFloat(cfg, newCellHeight);
                            else if (ch.getType() == int.class) ch.setInt(cfg, newCellHeight);
                            return;
                        } catch (NoSuchFieldException ignored) { }
                    }
                }
            }
        } catch (Throwable ignored) { }
    }

    private static Method findUniqueVoidMethod(Class<?> owner, Class<?>... params) {
        Method found = null;
        for (Method method : owner.getDeclaredMethods()) {
            if (method.getReturnType() == void.class
                    && java.util.Arrays.equals(method.getParameterTypes(), params)) {
                if (found != null) return null;
                found = method;
            }
        }
        return found;
    }

    private static Method findCellHeightMethod(Class<?> cells) {
        try {
            Method m = cells.getDeclaredMethod("e", int.class, int.class, boolean.class, boolean.class);
            if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class) return m;
        } catch (NoSuchMethodException ignored) { }
        return null;
    }

    private static Method findCellHeightStaticMethod(Class<?> cells) {
        try {
            Method m = cells.getDeclaredMethod("f", cells);
            if (Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class) return m;
        } catch (NoSuchMethodException ignored) { }
        return null;
    }

    private static Field findCellHeightField(Class<?> cells) {
        try {
            Field f = cells.getDeclaredField("f");
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == int.class) return f;
        } catch (NoSuchFieldException ignored) { }
        return null;
    }

    private static Field findRectField(Class<?> holder) {
        try {
            Field candidate = holder.getDeclaredField("a");
            if (!Modifier.isStatic(candidate.getModifiers())
                    && candidate.getType().isAssignableFrom(Rect.class)) {
                return candidate;
            }
        } catch (NoSuchFieldException ignored) { }
        for (Field f : holder.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers())
                    && f.getType().isAssignableFrom(Rect.class)) {
                return f;
            }
        }
        return null;
    }
}
