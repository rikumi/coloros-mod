package com.rikumi.colorosmod.hooks;

import android.content.Context;
import android.content.ContextWrapper;
import android.app.Activity;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import com.rikumi.colorosmod.XposedInit;

import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBool;

/** Keeps the application's original system resources instead of its private density override. */
public final class AppDensityHooks {
    private static final String KEY = "system_apps_follow_system_dpi";
    private static final AtomicBoolean sHealthHooked = new AtomicBoolean();
    private static final AtomicBoolean sWalletHooked = new AtomicBoolean();
    private static final AtomicBoolean sGalleryHooked = new AtomicBoolean();
    private static final AtomicBoolean sCloudHooked = new AtomicBoolean();
    private static final ThreadLocal<Integer> sWalletCompatResDepth = new ThreadLocal<>();

    private AppDensityHooks() {}

    public static void hookStore(ClassLoader loader) {
        String key = KEY;
        try {
            // The obfuscated names change; identify the adapter entry points by signature.
            Class<?> adapter = Class.forName("a.a.a.pge", false, loader);
            for (Method method : adapter.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers())) continue;
                Class<?>[] args = method.getParameterTypes();
                if (method.getReturnType() == void.class
                        && (Arrays.equals(args, new Class<?>[]{Context.class})
                        || Arrays.equals(args, new Class<?>[]{Context.class, int.class}))) {
                    override(method, key, null, -1, null, null);
                } else if (method.getReturnType() == boolean.class
                        && Arrays.equals(args, new Class<?>[]{Context.class})) {
                    override(method, key, false, -1, null, null);
                }
            }
        } catch (Throwable error) { log("Store density adapter: " + error); }
        for (String name : new String[]{"com.nearme.module.app.BaseApplication",
                "com.nearme.module.ui.activity.BaseActivity", "a.a.a.dt4", "a.a.a.oq0",
                "a.a.a.mq4", "a.a.a.nt2", "a.a.a.dli", "a.a.a.hhi", "a.a.a.nfi",
                "com.cdo.oaps.host.old.WebBridgeActivity",
                "com.heytap.cdo.client.detail.regionaldetail.zmaterial.activity.RegionalDetailBaseActivity",
                "com.heytap.cdo.client.shortcut.ShortCutBridgeActivity",
                "com.heytap.cdo.client.verify.VerifyPopupActivity",
                "com.heytap.market.appmanage.core.cn.move.MoveApplicationsActivity",
                "com.heytap.market.downloader.page.core.activity.ProductDetailHalfWindowActivity",
                "com.heytap.market.downloader.page.core.activity.ScoreAndCommentActivity",
                "com.nearme.cards.widget.view.ScreenShotsActivity",
                "com.nearme.uikit.widget.dialog.AdapterAlertDialogBuilder",
                "com.nearme.uikit.widget.dialog.AdapterNearAlertDialogBuilder"}) {
            try {
                Class<?> type = Class.forName(name, false, loader);
                if (name.equals("com.nearme.module.app.BaseApplication")
                        || name.equals("com.nearme.module.ui.activity.BaseActivity")) {
                    override(type.getDeclaredMethod("isNeedAdaptScreen"), key, false, -1, null, null);
                }
                deoptimize(type);
            } catch (Throwable error) { log("Store density " + name + ": " + error); }
        }
    }

    public static void hookHealth(ClassLoader loader) {
        if (loader == null || sHealthHooked.get()) return;
        String key = KEY;
        AtomicBoolean applied = new AtomicBoolean();
        int hookedCount = 0;
        try {
            Class<?> activity = Class.forName("com.heytap.health.base.base.BaseActivity", false, loader);
            Class<?> adapter = Class.forName("com.heytap.health.base.ui.p", false, loader);
            for (Method method : adapter.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers())) continue;
                Class<?>[] args = method.getParameterTypes();
                // Both getResources/configDensity and the multi-window scaling path use this gate.
                if (method.getReturnType() == boolean.class && Arrays.equals(args,
                        new Class<?>[]{int.class, Configuration.class, activity, int.class})) {
                    override(method, key, false, -1, applied, "health DPI fix applied");
                    hookedCount++;
                } else if (method.getReturnType() == int.class && Arrays.equals(args,
                        new Class<?>[]{int.class, int.class, int.class})) {
                    // onConfigurationChanged must retain the incoming density as well.
                    override(method, key, null, 1, applied, "health DPI fix applied");
                    hookedCount++;
                } else if (method.getReturnType() == void.class && Arrays.equals(args,
                        new Class<?>[]{Resources.class, Configuration.class})) {
                    // Prevent direct Resources/DisplayMetrics mutation even if another caller invokes it.
                    override(method, key, null, -1, applied, "health DPI fix applied");
                    hookedCount++;
                }
            }
            try {
                Class<?> dpiControl = Class.forName("com.heytap.health.base.base.a", false, loader);
                Method disable = dpiControl.getDeclaredMethod("isDisableDisplayDpiChange");
                override(disable, key, false, -1, applied, "health DPI fix applied");
                hookedCount++;
            } catch (Throwable error) { log("Health dpiControl hook: " + error); }
            try {
                Method shouldRecreate = activity.getDeclaredMethod("Z5", int.class);
                if (shouldRecreate.getReturnType() == boolean.class) {
                    override(shouldRecreate, key, false, -1, applied, "health DPI fix applied");
                    hookedCount++;
                }
            } catch (Throwable ignored) {}
            deoptimize(activity);
            for (String name : new String[]{"com.heytap.health.base.base.a",
                    "com.heytap.health.oobe.LaunchActivity",
                    "com.heytap.health.settings.me.settings2.permission.FeaturePermissionDetailActivity",
                    "com.heytap.health.sleep.SleepHistoryActivity"}) {
                try { deoptimize(Class.forName(name, false, loader)); }
                catch (Throwable error) { log("Health density caller " + name + ": " + error); }
            }
            if (hookedCount > 0) {
                sHealthHooked.set(true);
                log("HOOK OK health DPI adapters=" + hookedCount);
            }
        } catch (Throwable error) { log("Health density adapter: " + error); }
    }

    public static void hookWeather(ClassLoader loader) {
        try {
            Class<?> localUtils = Class.forName("com.oplus.weather.utils.LocalUtils", false, loader);
            Class<?> wrapper = Class.forName("androidx.appcompat.view.ContextThemeWrapper", false, loader);
            java.lang.reflect.Constructor<?> constructor = wrapper.getConstructor(Context.class, int.class);
            Class<?> shareActivity = XposedHelpers.findClassIfExists(
                    "com.oplus.weather.share.SharePreviewActivity", loader);
            XposedBridge.hookMethod(localUtils.getDeclaredMethod("setDefaultDisplay", Context.class),
                    new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            Context context = (Context) param.args[0];
                            if (context == null || isWrappedInstance(context, shareActivity)
                                    || !readBool(KEY, false, context)) return;
                            try {
                                // Keep the native theme and COUI overlays; only omit the forced density.
                                // Copy the configuration so neither the app nor its base resources mutate.
                                Configuration config = new Configuration(context.getResources().getConfiguration());
                                int theme = context.getResources().getIdentifier(
                                        "AppNoTitleTheme", "style", context.getPackageName());
                                if (theme == 0) theme = context.getResources().getIdentifier(
                                        "AppNoTitleTheme", "style", "com.coloros.weather2");
                                if (theme == 0) return;
                                Context themed = (Context) constructor.newInstance(
                                        context.createConfigurationContext(config), theme);
                                applyWeatherThemeOverlay(loader, themed);
                                param.setResult(themed);
                            } catch (Throwable error) { log("Weather system density context: " + error); }
                        }
                    });
            // Only deoptimize methods that can inline the density factory. Avoid touching
            // unrelated weather UI methods during startup.
            Class<?> main = Class.forName("com.oplus.weather.main.base.BaseWeatherMainActivity", false, loader);
            XposedBridge.deoptimize(main.getDeclaredMethod("attachBaseContext", Context.class));
            XposedBridge.deoptimize(main.getDeclaredMethod("updateDefaultRes", Configuration.class, Context.class));
            Class<?> extension = Class.forName("com.oplus.weather.ktx.ExtensionKt", false, loader);
            for (Method method : extension.getDeclaredMethods()) {
                if (method.getName().contains("fixedDensityContext_delegate")) XposedBridge.deoptimize(method);
            }
            XposedBridge.hookMethod(main.getDeclaredMethod("getResources"), new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Activity activity = (Activity) param.thisObject;
                    if (!readBool(KEY, false, activity)) return;
                    Context base = activity.getBaseContext();
                    if (base != null) restoreSystemDensity((Resources) param.getResult(), base.getResources());
                }
            });
        } catch (Throwable error) { log("Weather density adapter: " + error); }
    }

    private static void applyWeatherThemeOverlay(ClassLoader loader, Context context) throws Throwable {
        try {
            // OPPO Weather 17.15.10 moved COUI overlay setup behind this package-private adapter.
            Class<?> adapter = Class.forName("defpackage.ht", false, loader);
            Object manager = XposedHelpers.getStaticObjectField(adapter, "f10357a");
            XposedHelpers.callMethod(manager, "a", context);
            return;
        } catch (ClassNotFoundException | NoSuchFieldError ignored) {
            // Older OPPO Weather releases expose the public COUI overlay API.
        }
        Class<?> overlay = Class.forName("com.coui.appcompat.theme.COUIThemeOverlay", false, loader);
        Object manager = XposedHelpers.callStaticMethod(overlay, "getInstance");
        XposedHelpers.callMethod(manager, "applyThemeOverlays", context);
    }

    public static void hookWallet(ClassLoader loader) {
        if (loader == null || sWalletHooked.get()) return;
        AtomicBoolean applied = new AtomicBoolean();
        int hookedCount = 0;
        try {
            Class<?> autoSize = Class.forName("me.jessyan.autosize.AutoSize", false, loader);
            Method adapt = autoSize.getDeclaredMethod("autoConvertDensity",
                    android.app.Activity.class, float.class, boolean.class);
            override(adapt, KEY, null, -1, applied, "wallet DPI fix applied");
            hookedCount++;
            for (Method method : autoSize.getDeclaredMethods()) {
                Class<?>[] args = method.getParameterTypes();
                if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class
                        || !method.getName().equals("setDensity") || args.length != 5
                        || !android.app.Activity.class.isAssignableFrom(args[0])) continue;
                override(method, KEY, null, -1, applied, "wallet DPI fix applied");
                hookedCount++;
            }
            Class<?> callbacks = Class.forName(
                    "me.jessyan.autosize.ActivityLifecycleCallbacksImpl", false, loader);
            for (String name : new String[]{"onActivityCreated", "onActivityStarted"}) {
                Method method = name.equals("onActivityCreated")
                        ? callbacks.getDeclaredMethod(name, android.app.Activity.class, android.os.Bundle.class)
                        : callbacks.getDeclaredMethod(name, android.app.Activity.class);
                override(method, KEY, null, -1, applied, "wallet DPI fix applied");
                hookedCount++;
            }
        } catch (Throwable error) { log("Wallet AutoSize adapter: " + error); }

        try {
            // BaseActivity#screenAutoSize, BaseCompatActivity#getResources and payment pages call
            // AutoSizeCompat directly, bypassing AutoSize(Activity).
            Class<?> autoSizeCompat = Class.forName("me.jessyan.autosize.AutoSizeCompat", false, loader);
            Method compatAdapt = autoSizeCompat.getDeclaredMethod(
                    "autoConvertDensity", Resources.class, float.class, boolean.class);
            override(compatAdapt, KEY, null, -1, applied, "wallet DPI fix applied");
            hookedCount++;
            for (Method method : autoSizeCompat.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class
                        || !method.getName().equals("setDensity") || method.getParameterTypes().length != 5) {
                    continue;
                }
                override(method, KEY, null, -1, applied, "wallet DPI fix applied");
                hookedCount++;
            }
        } catch (Throwable error) { log("Wallet AutoSizeCompat adapter: " + error); }

        try {
            // Also block BaseActivity#screenAutoSize fallback that resets densityDpi to DENSITY_DEVICE_STABLE.
            Class<?> baseActivity = Class.forName("com.nearme.common.lib.BaseActivity", false, loader);
            Method screenAutoSize = baseActivity.getDeclaredMethod("screenAutoSize");
            override(screenAutoSize, KEY, null, -1, applied, "wallet DPI fix applied");
            hookedCount++;
            try {
                XposedBridge.deoptimize(baseActivity.getDeclaredMethod("getResources"));
            } catch (Throwable ignored) {}
        } catch (Throwable error) { log("Wallet BaseActivity.screenAutoSize: " + error); }

        try {
            // Guard BaseCompatActivity#getResources fallback when AutoSize is not initialized (e.g. large screens).
            Class<?> compatActivity = Class.forName("com.finshell.baseui.base.BaseCompatActivity", false, loader);
            Method compatGetResources = compatActivity.getDeclaredMethod("getResources");
            XposedBridge.hookMethod(compatGetResources, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Integer depth = sWalletCompatResDepth.get();
                    sWalletCompatResDepth.set(depth == null ? 1 : depth + 1);
                }
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Integer depth = sWalletCompatResDepth.get();
                    if (depth == null || depth <= 1) sWalletCompatResDepth.remove();
                    else sWalletCompatResDepth.set(depth - 1);
                }
            });
            for (Method method : Resources.class.getDeclaredMethods()) {
                if (!method.getName().equals("updateConfiguration") || method.getParameterTypes().length != 2
                        || method.getParameterTypes()[0] != Configuration.class
                        || method.getParameterTypes()[1] != DisplayMetrics.class) continue;
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        Integer depth = sWalletCompatResDepth.get();
                        if (depth == null || depth <= 0) return;
                        if (!readBool(KEY, false, XposedInit.currentApplication())) return;
                        if (param.args[0] instanceof Configuration && param.args[1] instanceof DisplayMetrics) {
                            Configuration config = (Configuration) param.args[0];
                            DisplayMetrics metrics = (DisplayMetrics) param.args[1];
                            if (metrics.densityDpi > 0) config.densityDpi = metrics.densityDpi;
                        }
                        if (applied.compareAndSet(false, true)) log("wallet DPI fix applied");
                        param.setResult(null);
                    }
                });
            }
            hookedCount++;
        } catch (Throwable error) { log("Wallet BaseCompatActivity guard: " + error); }

        if (hookedCount > 0) {
            sWalletHooked.set(true);
            log("HOOK OK wallet DPI adapters=" + hookedCount);
        }
    }

    public static void hookGallery(ClassLoader loader) {
        if (loader == null || sGalleryHooked.get()) return;
        AtomicBoolean applied = new AtomicBoolean();
        int hookedCount = 0;
        try {
            Class<?> base = Class.forName("com.oplus.gallery.basebiz.uikit.activity.BaseActivity", false, loader);
            Method adjust = findGalleryAdjustContextMethod(base);
            if (adjust != null) {
                XposedBridge.hookMethod(adjust, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        Context context = (Context) param.args[0];
                        if (context != null && readBool(KEY, false, context)) {
                            if (applied.compareAndSet(false, true)) log("gallery DPI fix applied");
                            param.setResult(context);
                        }
                    }
                });
                hookedCount++;
            }
            // Deoptimize callers so ART cannot retain inlined density adaptation in attachBaseContext,
            // onResume, or onConfigurationChanged.
            for (Method method : base.getDeclaredMethods()) {
                String name = method.getName();
                if ("attachBaseContext".equals(name) || "onResume".equals(name)
                        || "onConfigurationChanged".equals(name)) {
                    XposedBridge.deoptimize(method);
                }
            }
            XposedBridge.hookMethod(base.getDeclaredMethod("attachBaseContext", Context.class),
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            Activity activity = (Activity) param.thisObject;
                            if (!readBool(KEY, false, activity)) return;
                            Context baseContext = (Context) param.args[0];
                            if (baseContext != null) {
                                restoreSystemDensity(activity.getResources(), baseContext.getResources());
                            }
                        }
                    });
        } catch (Throwable error) { log("Gallery BaseActivity density adapter: " + error); }

        try {
            // DensityUtils.kt (com.oplus.aiunit.vision.fpf): onResume/onConfigurationChanged and several
            // fragments overwrite resources.getConfiguration().densityDpi via e(Resources, boolean, boolean)
            // and d(Configuration, int).
            Class<?> densityUtils = Class.forName("com.oplus.aiunit.vision.fpf", false, loader);
            for (Method method : densityUtils.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class) continue;
                Class<?>[] args = method.getParameterTypes();
                if (Arrays.equals(args, new Class<?>[]{Resources.class, boolean.class, boolean.class})
                        || Arrays.equals(args, new Class<?>[]{Configuration.class, int.class})) {
                    override(method, KEY, null, -1, applied, "gallery DPI fix applied");
                    hookedCount++;
                }
            }
        } catch (Throwable error) { log("Gallery DensityUtils adapter: " + error); }

        if (hookedCount > 0) {
            sGalleryHooked.set(true);
            log("HOOK OK gallery DPI adapters=" + hookedCount);
        }
    }

    public static void hookCloud(ClassLoader loader) {
        if (loader == null || sCloudHooked.get()) return;
        AtomicBoolean applied = new AtomicBoolean();
        int hookedCount = 0;
        try {
            // AppUtils.java (com.heytap.cloud.commonbase.utils.d):
            // m(Context, Resources) and n(Context, Configuration) overwrite densityDpi with
            // either the 360dp-derived value or IWindowManager.getInitialDisplayDensity(0).
            Class<?> appUtils = Class.forName("com.heytap.cloud.commonbase.utils.d", false, loader);
            for (Method method : appUtils.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers())) continue;
                Class<?>[] args = method.getParameterTypes();
                if (method.getReturnType() == void.class
                        && Arrays.equals(args, new Class<?>[]{Context.class, Resources.class})) {
                    override(method, KEY, null, -1, applied, "cloud DPI fix applied");
                    hookedCount++;
                } else if (method.getReturnType() == boolean.class
                        && Arrays.equals(args, new Class<?>[]{Context.class, Configuration.class})) {
                    override(method, KEY, false, -1, applied, "cloud DPI fix applied");
                    hookedCount++;
                }
            }
            for (String caller : new String[]{
                    "com.heytap.cloud.CloudHeytapApplication",
                    "com.heytap.cloud.ui.CloudBaseActivity"}) {
                try {
                    Class<?> type = Class.forName(caller, false, loader);
                    for (Method method : type.getDeclaredMethods()) {
                        String name = method.getName();
                        if ("attachBaseContext".equals(name) || "onConfigurationChanged".equals(name)) {
                            XposedBridge.deoptimize(method);
                        }
                    }
                } catch (Throwable error) { log("Cloud density caller " + caller + ": " + error); }
            }
            if (hookedCount > 0) {
                sCloudHooked.set(true);
                log("HOOK OK cloud DPI adapters=" + hookedCount);
            }
        } catch (Throwable error) { log("Cloud density adapter: " + error); }
    }

    private static Method findGalleryAdjustContextMethod(Class<?> base) {
        try {
            Method exact = base.getDeclaredMethod("r0", Context.class);
            if (exact.getReturnType() == Context.class) return exact;
        } catch (NoSuchMethodException ignored) {}
        for (Method method : base.getDeclaredMethods()) {
            if (method.isBridge() || method.isSynthetic()) continue;
            if (Modifier.isStatic(method.getModifiers())) continue;
            if (method.getReturnType() == Context.class
                    && Arrays.equals(method.getParameterTypes(), new Class<?>[]{Context.class})) {
                return method;
            }
        }
        return null;
    }

    private static boolean isWrappedInstance(Context context, Class<?> type) {
        if (type == null) return false;
        while (context != null) {
            if (type.isInstance(context)) return true;
            if (!(context instanceof ContextWrapper)) return false;
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == context) return false;
            context = base;
        }
        return false;
    }

    private static void restoreSystemDensity(Resources target, Resources system) {
        if (target == null || system == null) return;
        try {
            Configuration sourceConfig = system.getConfiguration();
            Configuration targetConfig = target.getConfiguration();
            if (sourceConfig.densityDpi == targetConfig.densityDpi) return;
            DisplayMetrics metrics = new DisplayMetrics();
            metrics.setTo(system.getDisplayMetrics());
            target.updateConfiguration(new Configuration(sourceConfig), metrics);
        } catch (Throwable error) {
            log("Restore app resource density: " + error);
        }
    }

    private static Context findContext(XC_MethodHook.MethodHookParam param) {
        if (param.thisObject instanceof Context) {
            return (Context) param.thisObject;
        }
        if (param.args != null) {
            for (Object arg : param.args) {
                if (arg instanceof Context) return (Context) arg;
            }
        }
        return null;
    }

    private static void override(Method method, String key, Object result, int resultArgument,
            AtomicBoolean applied, String appliedMessage) {
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (readBool(key, false, findContext(param))) {
                    if (applied != null && appliedMessage != null && applied.compareAndSet(false, true)) {
                        log(appliedMessage);
                    }
                    param.setResult(resultArgument >= 0 ? param.args[resultArgument] : result);
                }
            }
        });
    }

    private static void deoptimize(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            if (!Modifier.isAbstract(method.getModifiers()) && !Modifier.isNative(method.getModifiers())) {
                XposedBridge.deoptimize(method);
            }
        }
    }
}
