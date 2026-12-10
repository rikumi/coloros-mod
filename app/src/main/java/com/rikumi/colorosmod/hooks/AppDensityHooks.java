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

import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBool;

/** Keeps the application's original system resources instead of its private density override. */
public final class AppDensityHooks {
    private static final String KEY = "system_apps_follow_system_dpi";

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
                    override(method, key, null, -1);
                } else if (method.getReturnType() == boolean.class
                        && Arrays.equals(args, new Class<?>[]{Context.class})) {
                    override(method, key, false, -1);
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
                    override(type.getDeclaredMethod("isNeedAdaptScreen"), key, false, -1);
                }
                deoptimize(type);
            } catch (Throwable error) { log("Store density " + name + ": " + error); }
        }
    }

    public static void hookHealth(ClassLoader loader) {
        String key = KEY;
        try {
            Class<?> activity = Class.forName("com.heytap.health.base.base.BaseActivity", false, loader);
            Class<?> adapter = Class.forName("com.heytap.health.base.ui.p", false, loader);
            for (Method method : adapter.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers())) continue;
                Class<?>[] args = method.getParameterTypes();
                // Both getResources/configDensity and the multi-window scaling path use this gate.
                if (method.getReturnType() == boolean.class && Arrays.equals(args,
                        new Class<?>[]{int.class, Configuration.class, activity, int.class})) {
                    override(method, key, false, -1);
                } else if (method.getReturnType() == int.class && Arrays.equals(args,
                        new Class<?>[]{int.class, int.class, int.class})) {
                    // onConfigurationChanged must retain the incoming density as well.
                    override(method, key, null, 1);
                }
            }
            deoptimize(activity);
            for (String name : new String[]{"com.heytap.health.base.base.a",
                    "com.heytap.health.oobe.LaunchActivity",
                    "com.heytap.health.settings.me.settings2.permission.FeaturePermissionDetailActivity",
                    "com.heytap.health.sleep.SleepHistoryActivity"}) {
                try { deoptimize(Class.forName(name, false, loader)); }
                catch (Throwable error) { log("Health density caller " + name + ": " + error); }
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
        java.util.concurrent.atomic.AtomicBoolean applied = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            Class<?> autoSize = Class.forName("me.jessyan.autosize.AutoSize", false, loader);
            Method adapt = autoSize.getDeclaredMethod("autoConvertDensity",
                    android.app.Activity.class, float.class, boolean.class);
            XposedBridge.hookMethod(adapt, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    android.app.Activity activity = (android.app.Activity) param.args[0];
                    if (readBool(KEY, false, activity)) {
                        if (applied.compareAndSet(false, true)) log("wallet DPI fix applied");
                        param.setResult(null);
                    }
                }
            });
            int setterCount = 0;
            for (Method method : autoSize.getDeclaredMethods()) {
                Class<?>[] args = method.getParameterTypes();
                if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class
                        || !method.getName().equals("setDensity") || args.length != 5
                        || !android.app.Activity.class.isAssignableFrom(args[0])) continue;
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        android.app.Activity activity = (android.app.Activity) param.args[0];
                        if (readBool(KEY, false, activity)) param.setResult(null);
                    }
                });
                setterCount++;
            }
            if (setterCount == 0) throw new NoSuchMethodException("AutoSize.setDensity(Activity,...)");
            Class<?> callbacks = Class.forName(
                    "me.jessyan.autosize.ActivityLifecycleCallbacksImpl", false, loader);
            for (String name : new String[]{"onActivityCreated", "onActivityStarted"}) {
                Method method = name.equals("onActivityCreated")
                        ? callbacks.getDeclaredMethod(name, android.app.Activity.class, android.os.Bundle.class)
                        : callbacks.getDeclaredMethod(name, android.app.Activity.class);
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        android.app.Activity activity = (android.app.Activity) param.args[0];
                        if (readBool(KEY, false, activity)) param.setResult(null);
                    }
                });
            }
            hookConfigurationDensity(loader, "wallet");
            log("HOOK OK wallet DPI AutoSize entry and setters=" + setterCount);
        } catch (Throwable error) { log("Wallet density adapter: " + error); }
    }

    public static void hookGallery(ClassLoader loader) {
        java.util.concurrent.atomic.AtomicBoolean applied = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            Class<?> base = Class.forName("com.oplus.gallery.basebiz.uikit.activity.BaseActivity", false, loader);
            Method adjust = base.getDeclaredMethod("r0", Context.class);
            XposedBridge.hookMethod(adjust, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Context context = (Context) param.args[0];
                    if (context != null && readBool(KEY, false, context)) {
                        if (applied.compareAndSet(false, true)) log("gallery DPI fix applied");
                        param.setResult(context);
                    }
                }
            });
            // r0 is called directly from this method during attachBaseContext; deoptimize
            // only that callsite so ART cannot retain an inlined density adaptation.
            XposedBridge.deoptimize(base.getDeclaredMethod("attachBaseContext", Context.class));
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
            hookConfigurationDensity(loader, "gallery");
            log("HOOK OK gallery DPI BaseActivity.r0");
        } catch (Throwable error) { log("Gallery density adapter: " + error); }
    }

    /**
     * These apps install a private density override into Context/Configuration very early,
     * before their Activity adapters run. Normalize every app-created configuration context
     * and resource update to the current display density while the opt-in setting is enabled.
     */
    private static void hookConfigurationDensity(ClassLoader loader, String app) {
        try {
            String packageName = app.equals("wallet") ? "com.finshell.wallet" : "com.coloros.gallery3d";
            java.util.concurrent.atomic.AtomicBoolean applied = new java.util.concurrent.atomic.AtomicBoolean();
            for (Method method : Resources.class.getDeclaredMethods()) {
                if (!method.getName().equals("updateConfiguration") || method.getParameterTypes().length != 2
                        || method.getParameterTypes()[0] != Configuration.class
                        || method.getParameterTypes()[1] != DisplayMetrics.class) continue;
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!packageName.equals(XposedInit.currentProcessName())) return;
                        Context context = XposedInit.currentApplication();
                        if (context != null && !readBool(KEY, false, context)) return;
                        if (context == null && !readBool(KEY, false)) return;
                        DisplayMetrics systemMetrics = Resources.getSystem().getDisplayMetrics();
                        Configuration systemConfig = Resources.getSystem().getConfiguration();
                        if (param.args[0] instanceof Configuration) {
                            Configuration incoming = new Configuration((Configuration) param.args[0]);
                            incoming.densityDpi = systemConfig.densityDpi;
                            param.args[0] = incoming;
                        }
                        if (param.args[1] instanceof DisplayMetrics) {
                            DisplayMetrics incoming = new DisplayMetrics();
                            incoming.setTo(systemMetrics);
                            param.args[1] = incoming;
                        }
                        if (applied.compareAndSet(false, true))
                            log(app + " DPI system density restored at Resources.updateConfiguration");
                    }
                });
            }
            Method create = Context.class.getDeclaredMethod("createConfigurationContext", Configuration.class);
            XposedBridge.hookMethod(create, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Context context = (Context) param.thisObject;
                    if (context == null || !packageName.equals(context.getPackageName())
                            || !readBool(KEY, false, context) || !(param.args[0] instanceof Configuration)) return;
                    Configuration incoming = new Configuration((Configuration) param.args[0]);
                    incoming.densityDpi = Resources.getSystem().getConfiguration().densityDpi;
                    param.args[0] = incoming;
                }
            });
            log("HOOK OK " + app + " DPI system configuration adapters");
        } catch (Throwable error) { log(app + " DPI configuration hook: " + error); }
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

    private static void override(Method method, String key, Object result, int resultArgument) {
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Context context = null;
                if (param.args.length > 0 && param.args[0] instanceof Context) {
                    context = (Context) param.args[0];
                } else if (param.thisObject instanceof Context) {
                    context = (Context) param.thisObject;
                }
                if (readBool(key, false, context)) {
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
