package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;

import android.content.Context;
import android.content.res.Resources;
import com.rikumi.colorosmod.R;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Supplies plain specification inputs before Settings assembles its localized rows. */
final class AboutDeviceMarketingSources {
    private static final String INFO = "com.oplus.settings.feature.deviceinfo.";
    private static final ThreadLocal<ArrayDeque<Scope>> scopes = ThreadLocal.withInitial(ArrayDeque::new);
    private static final Map<Object, WeakReference<Object>> controllers = new WeakHashMap<>();

    static final class Scope {
        final String kind;
        final Context context;
        boolean wired, wireless;
        Scope(String kind, Context context) { this.kind = kind; this.context = context; }
    }

    static void enter(String kind, Context context) { scopes.get().push(new Scope(kind, context)); }
    static void exit() {
        ArrayDeque<Scope> stack = scopes.get();
        if (!stack.isEmpty()) stack.pop();
        if (stack.isEmpty()) scopes.remove();
    }
    private static Scope current() {
        if (!AboutDeviceMarketingHooks.enabled()) return null;
        return scopes.get().peek();
    }
    private static boolean in(String kind) {
        Scope scope = current();
        return scope != null && scope.kind.equals(kind);
    }
    static boolean powerPrepared(boolean wireless) {
        Scope scope = current();
        return scope != null && (wireless ? scope.wireless : scope.wired);
    }

    static void hook(ClassLoader loader) {
        // getText supplies the template to Resources.getString before String.format runs.
        install(Resources.class, "getText", 1, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                Scope scope = current();
                if (scope == null || p.hasThrowable()) return;
                Resources resources = (Resources) p.thisObject;
                try {
                    if (!resources.getResourcePackageName((int) p.args[0]).equals("com.android.settings")) return;
                    String name = resources.getResourceEntryName((int) p.args[0]);
                    if ((scope.kind.equals("charge") || scope.kind.equals("battery_charge"))
                            && (name.equals("device_wired_charging") || name.equals("device_wireless_charging"))) {
                        boolean wireless = name.equals("device_wireless_charging");
                        Context module = module(scope.context);
                        String template = module.getString(wireless ? R.string.ui_about_device_wireless_power
                                : R.string.ui_about_device_wired_power, "%1$sW");
                        p.setResult(template);
                        if (wireless) scope.wireless = true; else scope.wired = true;
                    } else if (scope.kind.equals("camera") && (name.equals("about_phone_camera_lumo")
                            || name.equals("about_phone_camera"))) {
                        p.setResult("");
                    } else if (scope.kind.equals("screen") && (name.equals("ultra_transparent_diamond_screen")
                            || name.equals("about_device_185_hz_refresh_rate_screen")
                            || name.startsWith("about_device_high_refresh_rate_screen"))) {
                        p.setResult("%1$s");
                    }
                } catch (Resources.NotFoundException ignored) { /* Framework or overlay resource. */ }
            }
        });

        Class<?> info = XposedHelpers.findClassIfExists(INFO + "DeviceInfoUtils", loader);
        Class<?> battery = XposedHelpers.findClassIfExists(INFO + "controller.BatteryCapacityPreferenceController", loader);
        XC_MethodHook batteryType = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (in("battery") || in("battery_charge")) p.setResult(null);
            }
        };
        install(info, "getBatteryType", 1, batteryType);
        install(battery, "getBatteryType", 1, batteryType);

        // Preserve the ROM's fold/display selection and fallback measurement, but use inches.
        install(info, "convertScreenPhysicsSizeIfNeed", 2, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (in("screen")) p.setResult(p.args[1]);
            }
        });
        install(info, "getDisplayScreenPhysicString", -1, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                if (!in("screen") || p.args.length == 0 || !(p.args[0] instanceof Context context)) return;
                String number = null;
                if (p.args.length == 1) {
                    try {
                        Object raw = XposedHelpers.callStaticMethod(info, "getScreenPhysicSizeByProperty", context);
                        if (raw instanceof CharSequence text) number = numericInches(text);
                    } catch (Throwable unavailable) { /* Let the ROM measure the display. */ }
                } else if (p.args.length == 3 && p.args[1] instanceof Number size) {
                    number = numericInches(size.toString());
                }
                if (number != null) p.setResult(module(context).getString(R.string.ui_about_device_screen_inches, number));
            }
        });

        Class<?> device = XposedHelpers.findClassIfExists("com.oplus.settings.utils.OplusDeviceInfoUtils", loader);
        Class<?> feature = XposedHelpers.findClassIfExists("com.oplus.settings.utils.CustomizeFeatureUtils", loader);
        XC_MethodHook noScreenCaption = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (in("screen")) p.setResult(false);
            }
        };
        install(device, "isProXDRDisplay", 0, noScreenCaption);
        install(device, "isSupportEyeProtection", 0, noScreenCaption);
        install(feature, "isSupportBrightProtectEyes", 0, noScreenCaption);
        // Some older formatters select the unit independently of convertScreenPhysicsSizeIfNeed.
        install(feature, "isShowScreenPhysicsSizeUnitCM", 0, noScreenCaption);

        XC_MethodHook cpu = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (in("cpu") && !p.hasThrowable() && p.getResult() instanceof String value)
                    p.setResult(value.replaceAll("®[\\uFE0E\\uFE0F]?", ""));
            }
        };
        install(info, "getCpuInfo", -1, cpu);
        install(device, "getCpuInfo", -1, cpu);

        // 17 has an extra component formatter; normalize after that component, before titles/rows.
        Class<?> camera = XposedHelpers.findClassIfExists(INFO + "DeviceCameraInfoItemPreference", loader);
        boolean hasComponentFormatter = install(camera, "formatCameraSpec", 1, cameraComponent());
        if (!hasComponentFormatter) install(info, "getDeviceCameraInfoAfterFormat", -1, cameraComponent());

        hookController(loader, "BatteryCapacityPreferenceController", "battery");
        hookController(loader, "CpuInfoPreferenceController", "cpu");
    }

    static String cameraDescription(CharSequence original) {
        CharSequence line = AboutDeviceMarketingHooks.singleLine(original);
        if (line == null) return null;
        String value = line.toString().replaceAll("(?<=\\d)00\\h*[万萬](?:像素|畫素)", "MP");
        Matcher repeated = Pattern.compile("(?<![\\d.])(\\d+(?:\\.\\d+)?MP)(?:\\h*[+＋]\\h*\\1(?=\\h*(?:[+＋]|$)))+").matcher(value);
        StringBuffer compact = new StringBuffer();
        while (repeated.find()) {
            String replacement = repeated.group(1) + "×" + repeated.group().split("[+＋]").length;
            repeated.appendReplacement(compact, Matcher.quoteReplacement(replacement));
        }
        repeated.appendTail(compact);
        return compact.toString();
    }

    private static XC_MethodHook cameraComponent() {
        return new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (in("camera") && !p.hasThrowable() && p.getResult() instanceof CharSequence value)
                    p.setResult(cameraDescription(value));
            }
        };
    }

    private static void hookController(ClassLoader loader, String name, String kind) {
        Class<?> type = XposedHelpers.findClassIfExists(INFO + "controller." + name, loader);
        if (type == null) return;
        installInherited(type, "getStatusText", 0, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (type.isInstance(p.thisObject)) enter(kind, context(p.thisObject));
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (type.isInstance(p.thisObject)) exit();
            }
        });
        installInherited(type, "updateState", 1, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!type.isInstance(p.thisObject)) return;
                controllers.put(p.args[0], new WeakReference<>(p.thisObject));
                enter(kind, context(p.thisObject));
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (type.isInstance(p.thisObject)) exit();
            }
        });
        installInherited(type, "updatePreferenceStatus", 2, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (type.isInstance(p.thisObject)) controllers.put(p.args[0], new WeakReference<>(p.thisObject));
            }
        });
    }

    private static Context context(Object controller) {
        try { return (Context) XposedHelpers.getObjectField(controller, "mContext"); }
        catch (Throwable unavailable) { return null; }
    }
    private static Context module(Context context) throws android.content.pm.PackageManager.NameNotFoundException {
        return context.createPackageContext(MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY)
                .createConfigurationContext(context.getResources().getConfiguration());
    }
    static String numericInches(CharSequence value) {
        if (value == null) return null;
        try {
            BigDecimal size = new BigDecimal(value.toString().trim());
            return size.signum() > 0 ? size.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() : null;
        } catch (NumberFormatException invalid) { return null; }
    }
    private static boolean install(Class<?> type, String name, int count, XC_MethodHook callback) {
        if (type == null) return false;
        boolean found = false;
        for (Method method : type.getDeclaredMethods()) {
            if (!method.getName().equals(name) || (count >= 0 && method.getParameterCount() != count)) continue;
            XposedBridge.deoptimize(method);
            XposedBridge.hookMethod(method, callback);
            found = true;
        }
        return found;
    }
    private static void installInherited(Class<?> type, String name, int count, XC_MethodHook callback) {
        for (Class<?> owner = type; owner != null; owner = owner.getSuperclass()) {
            if (install(owner, name, count, callback)) return;
        }
    }
    static void refresh() {
        for (var entry : new ArrayList<>(controllers.entrySet())) {
            Object controller = entry.getValue().get();
            if (controller == null) continue;
            try {
                Object value = XposedHelpers.callMethod(controller, "getStatusText");
                XposedHelpers.callMethod(controller, "updatePreferenceStatus", entry.getKey(), value);
            } catch (Throwable error) { log("about device source refresh: " + error); }
        }
    }
    static void cleanup() { controllers.clear(); scopes.remove(); }
    private AboutDeviceMarketingSources() {}
}
