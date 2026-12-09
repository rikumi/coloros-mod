package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.*;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.view.ViewGroup;
import android.widget.TextView;
import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedBridge;
import com.rikumi.colorosmod.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/** Change only the presentation of the ROM's About device specifications. */
public final class AboutDeviceMarketingHooks {
    public static final String KEY = "about_device_hide_marketing_enabled";
    private static final String INFO = "com.oplus.settings.feature.deviceinfo.";
    private static final java.util.Set<String> ITEM_TYPES = java.util.Set.of(
            "DeviceBatteryCapacityItemPreference", "DeviceCameraInfoItemPreference", "DeviceChargeInfoItemPreference",
            "DeviceScreenInfoItemPreference", "DeviceBatteryAndChargeInfoItemPreference", "DeviceInfoItemJumpPreference");
    private static final String[] PLATFORM_KEYS = {
            "tidal_architecture", "tidal_architecture_other", "tidal_architecture_humming" };
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Object, Boolean> preferences = new WeakHashMap<>();
    private static final Map<Object, Boolean> platforms = new WeakHashMap<>();
    private static final Map<Object, CharSequence> softwareVersions = new WeakHashMap<>();
    private static final Map<View, Binding> bindings = new WeakHashMap<>();
    private static boolean active = true, settingVisibility;
    private static final Runnable REFRESH = AboutDeviceMarketingHooks::refresh;

    static boolean enabled() { return active && readBoolCached(KEY, false); }

    public static void hook(XC_LoadPackage.LoadPackageParam lp) {
        AboutDeviceMarketingSources.hook(lp.classLoader);
        for (String name : new String[]{ "DeviceBatteryCapacityItemPreference", "DeviceCameraInfoItemPreference",
                "DeviceChargeInfoItemPreference", "DeviceScreenInfoItemPreference",
                "DeviceBatteryAndChargeInfoItemPreference", "DeviceInfoItemJumpPreference" }) {
            try {
                Class<?> preference = XposedHelpers.findClass(INFO + name, lp.classLoader);
                hookBinding(preference, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        if (!handlesPreference(p.thisObject, preference)) return;
                        View root = (View) XposedHelpers.getObjectField(p.args[0], "itemView");
                        AboutDeviceMarketingSources.enter(kind(p.thisObject, name), root.getContext());
                        Binding old = bindings.remove(root);
                        if (old != null) old.restore();
                    }
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (!handlesPreference(p.thisObject, preference)) return;
                        try {
                            if (p.hasThrowable()) return;
                            String kind = name;
                            if (name.equals("DeviceInfoItemJumpPreference")) {
                                String key = String.valueOf(XposedHelpers.callMethod(p.thisObject, "getKey"));
                                if (screenKey(key)) kind = "DeviceScreenInfoItemPreference";
                                else if (key.equals("battery_capacity")) kind = "DeviceBatteryCapacityItemPreference";
                                else if (!key.equals("cpu_info")) return;
                            }
                            preferences.put(p.thisObject, Boolean.TRUE);
                            if (!enabled()) return;
                            View root = (View) XposedHelpers.getObjectField(p.args[0], "itemView");
                            Binding binding = new Binding();
                            try {
                                apply(kind, root, binding);
                                bindings.put(root, binding);
                            } catch (Throwable error) {
                                binding.restore();
                                log("about device marketing bind: " + error);
                            }
                        } finally { AboutDeviceMarketingSources.exit(); }
                    }
                });
            } catch (Throwable error) { log("about device marketing unavailable: " + name + ": " + error); }
        }
        try {
            Class<?> controller = XposedHelpers.findClass(INFO + "controller.OplusBuildNumberPreferenceController", lp.classLoader);
            XposedBridge.hookAllMethods(controller, "putBuildNumber", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || !"phone_build_number".equals(p.args[1]) || p.args[0] == null) return;
                    try {
                        Object preference = p.args[0];
                        CharSequence original = (CharSequence) XposedHelpers.callMethod(preference, "getAssignment");
                        softwareVersions.put(preference, original);
                        if (enabled()) XposedHelpers.callMethod(preference, "setAssignment", singleLine(original));
                    } catch (Throwable error) { log("about device software version formatting: " + error); }
                }
            });
        } catch (Throwable error) { log("about device software version unavailable: " + error); }
        try {
            Class<?> fragment = XposedHelpers.findClass(INFO + "aboutphone.DeviceInfoFragment", lp.classLoader);
            XC_MethodHook page = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Object screen = XposedHelpers.callMethod(p.thisObject, "getPreferenceScreen");
                    if (screen == null) return;
                    for (String key : PLATFORM_KEYS) {
                        Object preference = XposedHelpers.callMethod(screen, "findPreference", key);
                        if (preference == null) continue;
                        if (!platforms.containsKey(preference))
                            platforms.put(preference, (Boolean) XposedHelpers.callMethod(preference, "isVisible"));
                        applyVisibility(preference);
                    }
                }
            };
            XposedBridge.hookAllMethods(fragment, "onCreate", page);
            XposedBridge.hookAllMethods(fragment, "onResume", page);
            XposedHelpers.findAndHookMethod("androidx.preference.Preference", lp.classLoader,
                    "setVisible", boolean.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (settingVisibility || !platforms.containsKey(p.thisObject)) return;
                            platforms.put(p.thisObject, (Boolean) p.args[0]);
                            if (enabled()) p.args[0] = false;
                        }
                    });
        } catch (Throwable error) { log("about device marketing platform visibility: " + error); }
    }

    private static void hookBinding(Class<?> preference, XC_MethodHook callback) {
        // Some ROMs put the entire binding implementation on a shared base class.
        for (Class<?> owner = preference; owner != null; owner = owner.getSuperclass()) {
            boolean found = false;
            for (java.lang.reflect.Method method : owner.getDeclaredMethods()) {
                if (!method.getName().equals("onBindViewHolder") || method.getParameterCount() != 1) continue;
                XposedBridge.deoptimize(method);
                XposedBridge.hookMethod(method, callback);
                found = true;
            }
            if (found) return;
        }
    }

    private static boolean handlesPreference(Object instance, Class<?> target) {
        for (Class<?> type = instance.getClass(); type != null; type = type.getSuperclass()) {
            if (type == target) return true;
            if (type.getName().startsWith(INFO) && ITEM_TYPES.contains(type.getSimpleName())) return false;
        }
        return false;
    }

    private static boolean screenKey(String key) {
        return java.util.Set.of("screen", "screen_info", "screen_size", "screen_specs", "screen_physics_size", "device_screen_info",
                "device_screen_size", "display_info", "display_size").contains(key);
    }

    private static String kind(Object preference, String name) {
        return switch (name) {
            case "DeviceBatteryCapacityItemPreference" -> "battery";
            case "DeviceCameraInfoItemPreference" -> "camera";
            case "DeviceChargeInfoItemPreference" -> "charge";
            case "DeviceScreenInfoItemPreference" -> "screen";
            case "DeviceBatteryAndChargeInfoItemPreference" -> "battery_charge";
            case "DeviceInfoItemJumpPreference" -> {
                String key = String.valueOf(XposedHelpers.callMethod(preference, "getKey"));
                yield screenKey(key) ? "screen" : key.equals("battery_capacity") ? "battery"
                        : key.equals("cpu_info") ? "cpu" : "other";
            }
            default -> "other";
        };
    }

    private static void apply(String name, View root, Binding binding) {
        switch (name) {
            case "DeviceBatteryAndChargeInfoItemPreference" -> {
                binding.parameterStyle(text(root, "device_charge_specs"));
            }
            case "DeviceBatteryCapacityItemPreference" -> {
                binding.hide(find(root, "battery_type"));
                // 原生右侧区域嵌套两层 LinearLayout；去掉名称后按整行中心对齐，
                // 避免最小行高与默认基线对齐仍把容量留在上方。
                View capacity = find(root, "battery_capacity");
                for (View view = capacity; view != null; ) {
                    if (view instanceof LinearLayout layout) binding.centerVertically(layout);
                    if (view == root) break;
                    view = view.getParent() instanceof View parent ? parent : null;
                }
            }
            case "DeviceCameraInfoItemPreference" -> {
                binding.hide(find(root, "device_camera_lumo_lin"));
                TextView front = text(root, "device_camera_info_front_content");
                TextView back = text(root, "device_camera_info_back_content");
                View frontRow = find(root, "device_camera_info_front_lin");
                View backRow = find(root, "device_camera_info_ly");
                String first = cameraValue(front, frontRow), second = cameraValue(back, backRow);
                if (first != null && second != null) {
                    int rearId = root.getResources().getIdentifier("device_camera_info_back", "string", root.getContext().getPackageName());
                    String rearLabel = rearId == 0 ? null : root.getContext().getString(rearId);
                    // 部分机型原生会交换两个 TextView 的内容，按本地化的后置标题判断。
                    binding.text(front, rearFirst(first, second, rearLabel));
                    binding.hide(backRow != null ? backRow : back);
                } else if (first != null) binding.text(front, first);
                else if (second != null) binding.text(back, second);
                binding.parameterStyle(front);
                binding.parameterStyle(back);
                for (String row : new String[]{"device_camera_info_front_lin", "device_camera_info_ly"}) {
                    View firstVisibleRow = find(root, row);
                    if (firstVisibleRow != null && firstVisibleRow.getVisibility() == View.VISIBLE) {
                        binding.topMargin(firstVisibleRow, 0);
                        break;
                    }
                }
            }
            case "DeviceChargeInfoItemPreference" -> {
                TextView wired = text(root, "text_wired_charging"), wireless = text(root, "text_wireless_charging");
                // The native formatter has already supplied the plain, localized power values.
                if (!visible(wired) || !visible(wireless)
                        || !AboutDeviceMarketingSources.powerPrepared(false)
                        || !AboutDeviceMarketingSources.powerPrepared(true)) return;
                binding.text(wired, wired.getText() + " / " + wireless.getText());
                binding.hide(wireless);
            }
            case "DeviceScreenInfoItemPreference" -> binding.hide(find(root, "text_eye"));
        }
    }

    private static boolean visible(TextView view) {
        return view != null && view.getVisibility() == View.VISIBLE
                && view.getText() != null && view.getText().length() > 0;
    }

    static CharSequence singleLine(CharSequence value) {
        return value == null ? null : value.toString().replaceAll("\\h*\\R[\\h\\v]*", " ");
    }

    static String rearFirst(String first, String second, String rearLabel) {
        return rearLabel != null && !rearLabel.isEmpty() && first.startsWith(rearLabel)
                ? first + " / " + second : second + " / " + first;
    }

    private static String cameraValue(TextView label, View row) {
        if (label == null || label.getVisibility() != View.VISIBLE
                || (row != null && row.getVisibility() != View.VISIBLE)) return null;
        String value = label.getText() == null ? null : label.getText().toString();
        return value == null || value.isBlank() ? null : value;
    }

    private static View find(View root, String name) {
        int id = root.getResources().getIdentifier(name, "id", root.getContext().getPackageName());
        return id == 0 ? null : root.findViewById(id);
    }
    private static TextView text(View root, String name) {
        View view = find(root, name);
        return view instanceof TextView ? (TextView) view : null;
    }

    private static final class Change {
        final WeakReference<View> view;
        final int visibility;
        final CharSequence text;
        Integer topMargin, gravity;
        Boolean baselineAligned;
        android.graphics.Typeface typeface;
        android.content.res.ColorStateList colors;
        float textSize, spacingExtra, spacingMultiplier;
        boolean includeFontPadding;
        Change(View target) {
            view = new WeakReference<>(target);
            visibility = target.getVisibility();
            text = target instanceof TextView label ? label.getText() : null;
        }
        void restore() {
            View target = view.get();
            if (target == null) return;
            if (target instanceof TextView label) {
                label.setText(text);
                if (colors != null) {
                    label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, textSize);
                    label.setTypeface(typeface);
                    label.setTextColor(colors);
                    label.setIncludeFontPadding(includeFontPadding);
                    label.setLineSpacing(spacingExtra, spacingMultiplier);
                }
            }
            target.setVisibility(visibility);
            if (gravity != null && target instanceof LinearLayout layout) {
                layout.setGravity(gravity);
                layout.setBaselineAligned(baselineAligned);
            }
            if (topMargin != null && target.getLayoutParams() instanceof ViewGroup.MarginLayoutParams margins) {
                margins.topMargin = topMargin;
                target.setLayoutParams(margins);
            }
        }
    }
    private static final class Binding {
        final ArrayList<Change> changes = new ArrayList<>();
        Change remember(View view) {
            for (Change change : changes) if (change.view.get() == view) return change;
            Change change = new Change(view);
            changes.add(change);
            return change;
        }
        void hide(View view) { if (view != null) { remember(view); view.setVisibility(View.GONE); } }
        void text(TextView view, String value) { if (view != null) { remember(view); view.setText(value); } }
        void parameterStyle(TextView view) {
            if (view == null) return;
            int style = view.getResources().getIdentifier("AboutPhoneDevicePrimaryMediumLabel",
                    "style", view.getContext().getPackageName());
            if (style == 0) return; // 旧版系统保持原有样式。
            Change change = remember(view);
            if (change.colors == null) {
                change.colors = view.getTextColors();
                change.typeface = view.getTypeface();
                change.textSize = view.getTextSize();
                change.spacingExtra = view.getLineSpacingExtra();
                change.spacingMultiplier = view.getLineSpacingMultiplier();
                change.includeFontPadding = view.getIncludeFontPadding();
            }
            // 与处理器、内存、容量等参数使用同一个系统样式，随主题和字号缩放。
            view.setTextAppearance(style);
            android.content.res.TypedArray values = view.getContext().obtainStyledAttributes(
                    style, new int[]{android.R.attr.lineHeight});
            try {
                int height = values.getDimensionPixelSize(0, 0);
                if (height > 0) view.setLineHeight(height);
            } finally { values.recycle(); }
        }
        void centerVertically(LinearLayout view) {
            Change change = remember(view);
            if (change.gravity == null) {
                change.gravity = view.getGravity();
                change.baselineAligned = view.isBaselineAligned();
            }
            view.setBaselineAligned(false);
            view.setGravity((view.getGravity() & ~Gravity.VERTICAL_GRAVITY_MASK) | Gravity.CENTER_VERTICAL);
        }
        void topMargin(View view, int value) {
            if (view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams margins && margins.topMargin != value) {
                Change change = remember(view);
                if (change.topMargin == null) change.topMargin = margins.topMargin;
                margins.topMargin = value;
                view.setLayoutParams(margins);
            }
        }
        void restore() { for (Change change : changes) change.restore(); }
    }

    private static void applyVisibility(Object preference) {
        Boolean original = platforms.get(preference);
        if (original == null) return;
        settingVisibility = true;
        try { XposedHelpers.callMethod(preference, "setVisible", enabled() ? false : original); }
        finally { settingVisibility = false; }
    }
    public static void onSettingsSnapshotPublished() {
        MAIN.removeCallbacks(REFRESH);
        MAIN.post(REFRESH);
    }
    private static void refresh() {
        for (Binding binding : bindings.values()) binding.restore();
        bindings.clear();
        AboutDeviceMarketingSources.refresh();
        for (var entry : new ArrayList<>(softwareVersions.entrySet())) {
            try {
                CharSequence value = entry.getValue();
                XposedHelpers.callMethod(entry.getKey(), "setAssignment", enabled() ? singleLine(value) : value);
            } catch (Throwable error) { log("about device software version refresh: " + error); }
        }
        for (Object preference : new ArrayList<>(platforms.keySet())) {
            try { applyVisibility(preference); }
            catch (Throwable error) { log("about device marketing visibility refresh: " + error); }
        }
        for (Object preference : new ArrayList<>(preferences.keySet())) {
            try { XposedHelpers.callMethod(preference, "notifyChanged"); }
            catch (Throwable error) { log("about device marketing refresh: " + error); }
        }
    }
    public static void cleanupForHotReload() {
        active = false;
        MAIN.removeCallbacks(REFRESH);
        refresh();
        platforms.clear(); preferences.clear(); softwareVersions.clear();
        AboutDeviceMarketingSources.cleanup();
    }
    private AboutDeviceMarketingHooks() {}
}
