package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.widget.TextView;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.WeakHashMap;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;

/** Keep ColorOS 17 clock measurement, RT Paint and AOD transitions on the same font. */
final class DigitalKeyguardFontHooks {
    private static final HashSet<Class<?>> installed = new HashSet<>();
    private static final WeakHashMap<View, Boolean> hosts = new WeakHashMap<>();
    private static boolean active = true;
    private static boolean textHooked;
    private static final WeakHashMap<TextView, Boolean> fontPadding = new WeakHashMap<>();
    private static final ThreadLocal<View> layoutClock = new ThreadLocal<>();
    private static final WeakHashMap<TextView, String> fontFeatures = new WeakHashMap<>();

    // Cached obfuscated pipeline handles (ColorOS 17.0.2.300+ R8 builds)
    private static volatile boolean obfuscatedPipelineResolved;
    private static Class<?> obfContextClass;
    private static Class<?> obfViewStateClass;
    private static Class<?> obfSceneClass;
    private static Class<?> obfContainerClass;
    private static Field obfContextRootField;
    private static Method obfBigLayoutMethod;
    private static Method obfSmallAodLayoutMethod;

    static void trackText(View host, TextView text) {
        track(host);
        if (active && readIntCached("keyguard_clock_font", 1) > 0) prepareText(text);
    }

    private static void prepareText(TextView text) {
        if (KeyguardClockFontHooks.privateGlyphs(text.getText())) return;
        fontPadding.putIfAbsent(text, text.getIncludeFontPadding());
        if (text.getIncludeFontPadding()) text.setIncludeFontPadding(false);
        CharSequence styled = glyphText(text, text.getText());
        if (styled != text.getText()) text.setText(styled);
    }

    static void track(View host) {
        if (!active || hosts.containsKey(host)) return;
        try {
            ClassLoader loader = host.getClass().getClassLoader();
            Class<?> digit = XposedHelpers.findClass(
                    "com.oplus.keyguard.clock.digital.ui.view.DigitalTimeView", loader);
            if (installed.add(digit)) {
                if (!textHooked) {
                    textHooked = true;
                    XposedHelpers.findAndHookMethod(TextView.class, "setText", CharSequence.class,
                            TextView.BufferType.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            TextView text = (TextView) p.thisObject;
                            if (active && fontPadding.containsKey(text)) p.args[0] = glyphText(text, (CharSequence) p.args[0]);
                        }
                    });
                }
                hookNativeSpacing(host, loader);
                int fontHooks = 0;
                for (Method method : digit.getDeclaredMethods()) {
                    Class<?>[] pts = method.getParameterTypes();
                    if (!Modifier.isStatic(method.getModifiers())
                            && (method.getName().equals("setFontStyle") || method.getName().equals("setFixedFontStyle"))
                            && pts.length >= 4 && pts[3] == Typeface.class) {
                        XposedBridge.hookMethod(method, createFontStyleHook(false, 0, 1, 3));
                        fontHooks++;
                    } else if (Modifier.isStatic(method.getModifiers())
                            && pts.length >= 5 && pts[0] == digit
                            && pts[1] == String.class && pts[2] == int.class
                            && pts[3] == int.class && pts[4] == Typeface.class) {
                        // ColorOS 17.0.2.300+ R8 inlines setFontStyle into its static default-arg bridge.
                        XposedBridge.hookMethod(method, createFontStyleHook(true, 1, 2, 4));
                        fontHooks++;
                    }
                }
                // Keep animation-measurement layout overrides aligned on R8 builds where
                // ClockTimeView#setFixedFontStyle assigns setLayoutTypefaceOverride directly.
                try {
                    XposedHelpers.findAndHookMethod(digit, "setLayoutTypefaceOverride", Typeface.class,
                            new XC_MethodHook() {
                                @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                                    if (!active || p.args[0] == null) return;
                                    View view = (View) p.thisObject;
                                    View clock = clockHost(view);
                                    if (clock == null || !KeyguardClockFontHooks.defaultTheme(clock)) return;
                                    int family = Math.max(0, Math.min(5, readIntCached("keyguard_clock_font", 1)));
                                    int weight = Math.max(0, Math.min(9, readIntCached("keyguard_clock_weight", 3))) * 100;
                                    if (family == 0 && weight == 0) return;
                                    p.args[0] = KeyguardClockFontHooks.resolve(view.getContext(), family, weight, (Typeface) p.args[0]);
                                }
                            });
                } catch (Throwable ignored) { }
                if (fontHooks == 0) log("digital keyguard font hook: no DigitalTimeView font setter matched");
            }
            hosts.put(host, false);
            refreshHost(host);
        } catch (Throwable error) { log("digital keyguard font hook failed: " + error); }
    }

    private static XC_MethodHook createFontStyleHook(boolean isStatic, int familyIndex, int weightIndex, int typefaceIndex) {
        return new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (!active) return;
                Object target = isStatic ? p.args[0] : p.thisObject;
                if (!(target instanceof View view)) return;
                if (view instanceof TextView text && KeyguardClockFontHooks.privateGlyphs(text.getText())) return;
                View clock = clockHost(view);
                if (clock == null || !KeyguardClockFontHooks.defaultTheme(clock)) return;
                int family = Math.max(0, Math.min(5, readIntCached("keyguard_clock_font", 1)));
                int weight = Math.max(0, Math.min(9, readIntCached("keyguard_clock_weight", 3))) * 100;
                if (family == 0 && weight == 0) return;
                p.args[typefaceIndex] = KeyguardClockFontHooks.resolve(
                        view.getContext(), family, weight, (Typeface) p.args[typefaceIndex]);
                if (weight > 0) p.args[weightIndex] = weight;
                // Inter and other replacement fonts have no HGHT axis. Native
                // tunable-font height constraints would crop their natural glyphs.
                if (family != 0) p.args[familyIndex] = "ColorOSModFont" + family;
            }
        };
    }

    private static View clockHost(View view) {
        for (View current = view; current != null;
                current = current.getParent() instanceof View parent ? parent : null)
            if (current.getClass().getName().equals("com.oplus.keyguard.clock.digital.ui.view.ClockTimeView")) return current;
        return null;
    }

    private static int readAppliedMetric(View host, String getter, String fallbackField) {
        try {
            Object val = XposedHelpers.callMethod(host, getter);
            if (val instanceof Number n) return Math.round(n.floatValue());
        } catch (Throwable ignored) { }
        return XposedHelpers.getIntField(host, fallbackField);
    }

    private static void invokeApplyFontStyle(View host, int weight, int height) throws Throwable {
        Class<?> cls = host.getClass();
        Method unobs = XposedHelpers.findMethodExactIfExists(cls, "applyFontStyle",
                boolean.class, boolean.class, int.class, int.class);
        if (unobs != null) {
            unobs.setAccessible(true);
            unobs.invoke(host, false, false, weight, height);
            return;
        }
        // ColorOS 17.0.2.300+ R8: d(int weight, int height, boolean z, boolean z2)
        for (Method m : cls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 4 && pt[0] == int.class && pt[1] == int.class
                    && pt[2] == boolean.class && pt[3] == boolean.class) {
                m.setAccessible(true);
                m.invoke(host, weight, height, false, false);
                return;
            }
        }
    }

    private static void invokeClearFixedFontStyle(View host, int weight, int height) throws Throwable {
        Class<?> cls = host.getClass();
        Method unobs = XposedHelpers.findMethodExactIfExists(cls, "setFixedFontStyle",
                int.class, int.class, boolean.class);
        if (unobs != null) {
            unobs.setAccessible(true);
            unobs.invoke(host, weight, height, true);
            return;
        }
        // ColorOS 17.0.2.300+ R8: ClockTimeView#p(w, h, true) solely clears each digit's
        // layoutTypefaceOverride; call the public API directly to avoid colliding with
        // coloring method c(int, int, boolean).
        for (Object digit : (Iterable<?>) XposedHelpers.callMethod(host, "getDigitalTimeViews")) {
            if (digit != null) XposedHelpers.callMethod(digit, "setLayoutTypefaceOverride", (Object) null);
        }
    }

    private static void invokeApplyFontFeatureSettings(View host, boolean monospace) {
        Method unobs = XposedHelpers.findMethodExactIfExists(host.getClass(), "applyFontFeatureSettings", boolean.class);
        if (unobs != null) {
            try { unobs.setAccessible(true); unobs.invoke(host, monospace); return; }
            catch (Throwable ignored) { }
        }
        String feature = monospace ? "tnum" : null;
        for (Object digit : (Iterable<?>) XposedHelpers.callMethod(host, "getDigitalTimeViews")) {
            for (String getter : new String[]{"getVisibleTextView", "getInVisibleTextView"}) {
                if (XposedHelpers.callMethod(digit, getter) instanceof TextView text) {
                    text.setFontFeatureSettings(feature);
                }
            }
        }
    }

    private static void refreshHost(View host) {
        boolean customize = active && KeyguardClockFontHooks.customized();
        boolean wasCustomized = Boolean.TRUE.equals(hosts.get(host));
        if (!customize && !wasCustomized) return;
        hosts.put(host, customize);
        // Capture before the native setter changes both visible and animation digits.
        for (Object digit : (Iterable<?>) XposedHelpers.callMethod(host, "getDigitalTimeViews"))
            for (String getter : new String[]{"getVisibleTextView", "getInVisibleTextView"})
                if (XposedHelpers.callMethod(digit, getter) instanceof TextView text
                        && !fontFeatures.containsKey(text)) fontFeatures.put(text, text.getFontFeatureSettings());
        try {
            int weight = readAppliedMetric(host, "getFontWeight", "appliedFontWeight");
            int height = readAppliedMetric(host, "getFontHeight", "appliedFontHeight");
            invokeApplyFontStyle(host, weight, height);
            // Drop a native typeface retained only for animation measurement.
            invokeClearFixedFontStyle(host, weight, height);
        } catch (Throwable error) {
            log("digital keyguard font refresh apply failed: " + error);
        }
        if (customize && KeyguardClockFontHooks.defaultTheme(host))
            invokeApplyFontFeatureSettings(host, readBoolCached("keyguard_clock_monospace", true));
        for (Object digit : (Iterable<?>) XposedHelpers.callMethod(host, "getDigitalTimeViews")) {
            for (String getter : new String[]{"getVisibleTextView", "getInVisibleTextView"}) {
                Object child = XposedHelpers.callMethod(digit, getter);
                if (!(child instanceof TextView text)) continue;
                int family = readIntCached("keyguard_clock_font", 1);
                if (customize && family > 0 && KeyguardClockFontHooks.defaultTheme(host)) {
                    prepareText(text);
                } else {
                    Boolean padding = fontPadding.remove(text);
                    if (padding != null) {
                        text.setIncludeFontPadding(padding);
                        removeGlyphSpans(text);
                    }
                    if (!customize && fontFeatures.containsKey(text))
                        text.setFontFeatureSettings(fontFeatures.get(text));
                }
            }
        }
        host.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (host.getViewTreeObserver().isAlive()) host.getViewTreeObserver().removeOnPreDrawListener(this);
                if (active) try { relayoutNative(host); }
                catch (Throwable error) { log("digital clock native relayout failed: " + error); }
                return true;
            }
        });
        host.requestLayout();
        host.invalidate();
    }

    private static final String PIPELINE = "com.oplus.keyguard.clock.digital.ui.pipeline.";

    private static void hookNativeSpacing(View host, ClassLoader loader) {
        Class<?> scenes = XposedHelpers.findClassIfExists("com.oplus.keyguard.clock.digital.domain.state.Scene", loader);
        if (scenes != null) {
            hookUnobfuscatedSpacing(scenes, loader);
            return;
        }
        try {
            hookObfuscatedSpacing(host, loader);
        } catch (Throwable error) {
            log("digital clock obfuscated spacing hook unavailable: " + error);
        }
    }

    private static void hookUnobfuscatedSpacing(Class<?> scenes, ClassLoader loader) {
        String[][] handlers = {{"KeyguardBigViewLayoutHandler", "KEYGUARD_BIG"},
                {"KeyguardSmallViewLayoutHandler", "KEYGUARD_SMALL"}, {"AodViewLayoutHandler", "AOD"}};
        for (String[] handler : handlers) {
            Class<?> type = XposedHelpers.findClass(PIPELINE + "handler." + handler[0], loader);
            Object scene = XposedHelpers.getStaticObjectField(scenes, handler[1]);
            for (String name : new String[]{"applyCenterHorizontalLayout", "applyStartHorizontalLayout", "applyCenterVerticalLayout"})
                XposedBridge.hookAllMethods(type, name, new XC_MethodHook() {});
            XposedBridge.hookAllMethods(type, "applyClockStyleLayout", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    p.setObjectExtra("previousClockSpacing", layoutClock.get());
                    layoutClock.remove();
                    if (!active || readIntCached("keyguard_clock_font", 1) == 0) return;
                    Object map = XposedHelpers.callMethod(p.args[0], "getSceneViewMap");
                    Object entry = ((java.util.Map<?, ?>) map).get(scene);
                    if (entry == null) return;
                    Object single = XposedHelpers.callMethod(entry, "getSingleClockView");
                    Object clock = single == null ? null : XposedHelpers.callMethod(single, "getClockTimeView");
                    if (clock instanceof View view && KeyguardClockFontHooks.defaultTheme(view)) layoutClock.set(view);
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Object previous = p.getObjectExtra("previousClockSpacing");
                    if (previous instanceof View view) layoutClock.set(view); else layoutClock.remove();
                }
            });
            String gapMethod = handler[0].startsWith("Aod") ? "getAodTimeGap" : "getClockTimeMargin";
            XposedBridge.hookAllMethods(type, gapMethod, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Float gap = nativeGap();
                    if (gap != null && !p.hasThrowable()) {
                        if (gapMethod.equals("getAodTimeGap")) p.setResult(Math.round(gap));
                        else p.setResult(gap);
                    }
                }
            });
        }
        XposedBridge.hookAllMethods(XposedHelpers.findClass(PIPELINE + "RenderPipelineContext", loader),
                "getDimenSize", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                View clock = layoutClock.get();
                Float gap = nativeGap();
                if (clock == null || gap == null || p.hasThrowable()) return;
                String name = clock.getResources().getResourceEntryName((Integer) p.args[0]);
                if (name.startsWith("digital_clock_") && name.contains("_time_margin_start"))
                    p.setResult(Math.round(gap));
            }
        });
    }

    private static View findClockTimeInRoot(View root) {
        if (root == null) return null;
        if (root.getClass().getName().equals("com.oplus.keyguard.clock.digital.ui.view.ClockTimeView")) return root;
        if (root instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findClockTimeInRoot(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View clockFromObfContext(Object ctx) {
        if (ctx == null || obfContextRootField == null) return null;
        try {
            Object root = obfContextRootField.get(ctx);
            if (!(root instanceof View rootView)) return null;
            return findClockTimeInRoot(rootView);
        } catch (Throwable ignored) { return null; }
    }

    private static void hookObfuscatedSpacing(View host, ClassLoader loader) throws Throwable {
        Class<?> rootClass = XposedHelpers.findClass(
                "com.oplus.keyguard.clock.digital.ui.view.ClockViewRoot", loader);
        Method getState = rootClass.getDeclaredMethod("getRenderedViewState");
        Class<?> viewStateClass = getState.getReturnType();
        Method getContainer = rootClass.getDeclaredMethod("getClockContainer");
        Class<?> containerClass = getContainer.getReturnType();

        // Discover RenderPipelineContext (uk1) from ClockTimeView's (ctx, timeState, timeState) method.
        Class<?> ctxClass = null;
        for (Method m : host.getClass().getDeclaredMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            if (!Modifier.isStatic(m.getModifiers()) && pt.length == 3
                    && pt[1] == pt[2] && !pt[0].isPrimitive() && !pt[1].isPrimitive()) {
                for (Field f : pt[0].getDeclaredFields()) {
                    if (f.getType() == rootClass) {
                        ctxClass = pt[0];
                        f.setAccessible(true);
                        obfContextRootField = f;
                        break;
                    }
                }
                if (ctxClass != null) break;
            }
        }
        if (ctxClass == null) return;
        obfContextClass = ctxClass;
        obfViewStateClass = viewStateClass;
        obfContainerClass = containerClass;

        // Discover Scene enum (xn1) from ViewState fields: enum with KEYGUARD_BIG and AOD.
        Class<?> sceneClass = null;
        for (Field f : viewStateClass.getDeclaredFields()) {
            Class<?> ft = f.getType();
            if (!ft.isEnum() && !Enum.class.isAssignableFrom(ft)) continue;
            Object[] consts = ft.getEnumConstants();
            if (consts == null) {
                try {
                    Method values = ft.getDeclaredMethod("values");
                    values.setAccessible(true);
                    Object arr = values.invoke(null);
                    if (arr instanceof Object[] objs) consts = objs;
                } catch (Throwable ignored) { }
            }
            if (consts == null) continue;
            boolean hasBig = false, hasAod = false;
            for (Object c : consts) {
                String n = c instanceof Enum<?> e ? e.name() : String.valueOf(c);
                if ("KEYGUARD_BIG".equals(n)) hasBig = true;
                else if ("AOD".equals(n)) hasAod = true;
            }
            if (hasBig && hasAod) { sceneClass = ft; break; }
        }
        obfSceneClass = sceneClass;

        // Hook RenderPipelineContext#b(int) (getDimenSize)
        for (Method m : ctxClass.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class
                    && m.getParameterCount() == 1 && m.getParameterTypes()[0] == int.class) {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        View clock = layoutClock.get();
                        Float gap = nativeGap();
                        if (clock == null || gap == null || p.hasThrowable()) return;
                        try {
                            String name = clock.getResources().getResourceEntryName((Integer) p.args[0]);
                            if (name.startsWith("digital_clock_")
                                    && (name.contains("_time_margin_start") || name.contains("_time_element_gap"))) {
                                p.setResult(Math.round(gap));
                            }
                        } catch (Throwable ignored) { }
                    }
                });
            }
        }

        // Hook 17.0.2.300 R8 layout handlers if present (validated strictly by parameter & return types).
        Class<?> bigHandler = XposedHelpers.findClassIfExists("xy0", loader);
        if (bigHandler != null) {
            Method bigLayout = XposedHelpers.findMethodExactIfExists(bigHandler, "l", ctxClass);
            if (bigLayout != null && Modifier.isStatic(bigLayout.getModifiers()) && bigLayout.getReturnType() == void.class) {
                obfBigLayoutMethod = bigLayout;
                XposedBridge.hookMethod(bigLayout, createObfLayoutScopeHook(0));
            }
            Method bigGap = XposedHelpers.findMethodExactIfExists(bigHandler, "i", viewStateClass, Context.class, boolean.class);
            if (bigGap != null && Modifier.isStatic(bigGap.getModifiers()) && bigGap.getReturnType() == float.class) {
                XposedBridge.hookMethod(bigGap, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        Float gap = nativeGap();
                        if (gap != null && !p.hasThrowable()) p.setResult(gap);
                    }
                });
            }
        }
        Class<?> smallAodHandler = XposedHelpers.findClassIfExists("q01", loader);
        if (smallAodHandler != null && sceneClass != null) {
            Method smallLayout = XposedHelpers.findMethodExactIfExists(smallAodHandler, "a", containerClass, ctxClass, sceneClass);
            if (smallLayout != null && Modifier.isStatic(smallLayout.getModifiers()) && smallLayout.getReturnType() == void.class) {
                obfSmallAodLayoutMethod = smallLayout;
                XposedBridge.hookMethod(smallLayout, createObfLayoutScopeHook(1));
            }
        }
        Class<?> aodGapOwner = XposedHelpers.findClassIfExists("p62", loader);
        if (aodGapOwner != null) {
            Method aodGap = XposedHelpers.findMethodExactIfExists(aodGapOwner, "E", ctxClass, float.class, float.class);
            if (aodGap != null && Modifier.isStatic(aodGap.getModifiers()) && aodGap.getReturnType() == int.class) {
                XposedBridge.hookMethod(aodGap, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        Float gap = nativeGap();
                        if (gap != null && !p.hasThrowable()) p.setResult(Math.round(gap));
                    }
                });
            }
        }
        obfuscatedPipelineResolved = true;
    }

    private static XC_MethodHook createObfLayoutScopeHook(int ctxArgIndex) {
        return new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                p.setObjectExtra("previousClockSpacing", layoutClock.get());
                layoutClock.remove();
                if (!active || readIntCached("keyguard_clock_font", 1) == 0) return;
                View clock = clockFromObfContext(p.args[ctxArgIndex]);
                if (clock != null && KeyguardClockFontHooks.defaultTheme(clock)) layoutClock.set(clock);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object previous = p.getObjectExtra("previousClockSpacing");
                if (previous instanceof View view) layoutClock.set(view); else layoutClock.remove();
            }
        };
    }

    private static Float nativeGap() {
        View clock = layoutClock.get();
        if (!active || clock == null || !readBoolCached("keyguard_clock_spacing_enabled", true)) return null;
        for (Object digit : (Iterable<?>) XposedHelpers.callMethod(clock, "getDigitalTimeViews"))
            if (XposedHelpers.callMethod(digit, "getVisibleTextView") instanceof TextView text) {
                float tracking = (Math.max(-6, Math.min(14, readIntCached("keyguard_clock_spacing", 0))) - 4) / 100f;
                return text.getTextSize() * tracking;
            }
        return null;
    }

    private static void relayoutNative(View host) {
        for (View parent = host; parent != null; parent = parent.getParent() instanceof View view ? view : null) {
            if (!parent.getClass().getName().equals("com.oplus.keyguard.clock.digital.ui.view.ClockViewRoot")) continue;
            Object state = XposedHelpers.callMethod(parent, "getRenderedViewState");
            if (state == null) return;
            ClassLoader loader = parent.getClass().getClassLoader();
            Class<?> unobsCtx = XposedHelpers.findClassIfExists(PIPELINE + "RenderPipelineContext", loader);
            if (unobsCtx != null) {
                Object context = XposedHelpers.newInstance(unobsCtx, parent, state, state, false, state);
                for (String name : new String[]{"KeyguardBigViewLayoutHandler", "KeyguardSmallViewLayoutHandler", "AodViewLayoutHandler"}) {
                    Class<?> type = XposedHelpers.findClass(PIPELINE + "handler." + name, loader);
                    XposedHelpers.callMethod(XposedHelpers.getStaticObjectField(type, "INSTANCE"),
                            "runTransitionSyncLayout$KeyguardPersonalityClocks_release", context);
                }
                return;
            }
            if (obfuscatedPipelineResolved && obfContextClass != null) {
                try {
                    Object context = XposedHelpers.newInstance(obfContextClass, parent, state, state, false, state);
                    if (obfBigLayoutMethod != null) {
                        obfBigLayoutMethod.setAccessible(true);
                        obfBigLayoutMethod.invoke(null, context);
                    }
                    if (obfSmallAodLayoutMethod != null && obfSceneClass != null) {
                        Object container = XposedHelpers.callMethod(parent, "getClockContainer");
                        if (container != null) {
                            Object[] scenes = obfSceneClass.getEnumConstants();
                            if (scenes != null) {
                                obfSmallAodLayoutMethod.setAccessible(true);
                                for (Object s : scenes) {
                                    String n = ((Enum<?>) s).name();
                                    if ("KEYGUARD_SMALL".equals(n) || "AOD".equals(n)) {
                                        obfSmallAodLayoutMethod.invoke(null, container, context, s);
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable error) {
                    log("digital clock obfuscated relayout failed: " + error);
                }
            }
            return;
        }
    }

    private static CharSequence glyphText(TextView owner, CharSequence text) {
        if (text == null || text.length() == 0 || text instanceof Spanned spans
                && spans.getSpans(0, text.length(), GlyphSpan.class).length > 0) return text;
        SpannableString result = new SpannableString(text);
        result.setSpan(new GlyphSpan(owner), 0, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return result;
    }

    /** Use the digit ink bounds for line height, rather than the font's tall ascent. */
    private static final class GlyphSpan extends ReplacementSpan {
        final java.lang.ref.WeakReference<TextView> owner;
        GlyphSpan(TextView text) { owner = new java.lang.ref.WeakReference<>(text); }
        @Override public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            if (fm != null) {
                Rect bounds = new Rect();
                paint.getTextBounds("0123456789", 0, 10, bounds);
                fm.top = fm.ascent = bounds.top;
                fm.bottom = fm.descent = bounds.bottom;
                fm.leading = 0;
            }
            return Math.max(1, Math.round(paint.measureText(text, start, end)));
        }
        @Override public void draw(Canvas canvas, CharSequence text, int start, int end,
                float x, int top, int y, int bottom, Paint paint) {
            String glyph = text.subSequence(start, end).toString();
            float offset = 0;
            if (glyph.equals(":") || glyph.equals("：")) {
                Rect digits = new Rect(), colon = new Rect();
                paint.getTextBounds("0123456789", 0, 10, digits);
                paint.getTextBounds(glyph, 0, glyph.length(), colon);
                offset = digits.exactCenterY() - colon.exactCenterY();
            }
            canvas.drawText(glyph, x, y + offset, paint);
        }
    }

    static void refresh() {
        if (active) for (View host : new ArrayList<>(hosts.keySet())) refreshHost(host);
    }

    static ArrayList<View> captureHosts() { return new ArrayList<>(hosts.keySet()); }

    private static void removeGlyphSpans(TextView text) {
        if (!(text.getText() instanceof Spanned spans)) return;
        GlyphSpan[] glyphs = spans.getSpans(0, spans.length(), GlyphSpan.class);
        if (glyphs.length == 0) return;
        SpannableString restored = new SpannableString(spans);
        for (GlyphSpan glyph : glyphs) restored.removeSpan(glyph);
        text.setText(restored);
    }

    static void cleanup() {
        active = false;
        for (View host : new ArrayList<>(hosts.keySet())) refreshHost(host);
        // Animation can retain text views that are no longer returned by the host.
        // Remove every old-generation span so those views cannot retain its loader.
        for (var entry : fontPadding.entrySet()) {
            entry.getKey().setIncludeFontPadding(entry.getValue());
            removeGlyphSpans(entry.getKey());
        }
        for (var entry : fontFeatures.entrySet()) entry.getKey().setFontFeatureSettings(entry.getValue());
        fontFeatures.clear();
        hosts.clear();
        fontPadding.clear();
    }
}
