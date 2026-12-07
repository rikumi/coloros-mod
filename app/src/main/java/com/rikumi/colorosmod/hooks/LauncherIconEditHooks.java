package com.rikumi.colorosmod.hooks;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.BitmapDrawable;
import android.os.*;
import android.view.View;
import android.widget.ImageView;
import com.rikumi.colorosmod.xposed.*;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.rikumi.colorosmod.XposedInit.*;

/** Replaces only the native edit panel's icon picker; native rename/save/reset remain intact. */
final class LauncherIconEditHooks {
    static final String KEY = "launcher_icon_edit_enabled";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Object, java.lang.ref.WeakReference<PickerClick>> PANELS = new WeakHashMap<>();
    private static volatile boolean active;
    private static boolean enabled() { return active && readBoolCached(KEY, false); }

    static void hook(XC_LoadPackage.LoadPackageParam lp) {
        if (!"com.android.launcher".equals(lp.processName)) return;
        Class<?> panel = XposedHelpers.findClass("com.oplus.uxicon.ui.ui.UxEditPanelFragment", lp.classLoader);
        // Resolve stable fields first, before installing any callbacks.
        for (String field : new String[]{"mChangeIconClickListener", "mPreviewImage", "mDialogView",
                "mPreviewDrawable", "mNeedRemoveFile", "mLastIconChooseResult"}) XposedHelpers.findField(panel, field);
        LauncherIconFileChooser.hook(lp);
        active = true;
        XC_MethodHook bind = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (enabled()) bindPanel(p.thisObject);
            }
        };
        // The panel's build method is obfuscated. Rebind after void methods only;
        // this also covers its asynchronous icon-pack availability callback.
        for (Method method : panel.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class || method.getName().startsWith("on")) continue;
            XposedBridge.hookMethod(method, bind);
        }
        XposedBridge.hookAllMethods(panel, "onDestroy", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                java.lang.ref.WeakReference<PickerClick> ref = PANELS.remove(p.thisObject);
                PickerClick click = ref == null ? null : ref.get();
                if (click != null) click.dismiss();
            }
        });
        XposedBridge.hookAllMethods(panel, "onConfigurationChanged", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                java.lang.ref.WeakReference<PickerClick> ref = PANELS.get(p.thisObject);
                PickerClick click = ref == null ? null : ref.get();
                if (click != null) click.dismiss();
            }
        });
    }

    private static void bindPanel(Object panel) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            java.lang.ref.WeakReference<Object> ref = new java.lang.ref.WeakReference<>(panel);
            MAIN.post(() -> { if (enabled() && ref.get() != null) bindPanel(ref.get()); });
            return;
        }
        try {
            Dialog dialog = (Dialog) XposedHelpers.getObjectField(panel, "mDialogView");
            ImageView preview = (ImageView) XposedHelpers.getObjectField(panel, "mPreviewImage");
            if (dialog == null || !dialog.isShowing() || preview == null) return;
            View.OnClickListener listener = (View.OnClickListener) XposedHelpers.getObjectField(panel, "mChangeIconClickListener");
            java.lang.ref.WeakReference<PickerClick> ref = PANELS.get(panel);
            PickerClick click = ref == null ? null : ref.get();
            if (!(listener instanceof PickerClick)) {
                if (click != null) click.dismiss();
                click = new PickerClick(panel, listener);
                PANELS.put(panel, new java.lang.ref.WeakReference<>(click));
                XposedHelpers.setObjectField(panel, "mChangeIconClickListener", click);
            } else click = (PickerClick) listener;
            Context context = preview.getContext();
            int iconId = context.getResources().getIdentifier("edit_icon", "id", context.getPackageName());
            int buttonId = context.getResources().getIdentifier("edit_icon_button", "id", context.getPackageName());
            View icon = dialog.findViewById(iconId), button = dialog.findViewById(buttonId);
            if (icon != null) icon.setOnClickListener(click);
            if (button != null) { button.setVisibility(View.VISIBLE); button.setOnClickListener(click); }
        } catch (Throwable error) { log("Cannot bind native icon picker: " + error); }
    }

    private static final class PickerClick implements View.OnClickListener {
        private final java.lang.ref.WeakReference<Object> panel;
        private final View.OnClickListener original;
        private LauncherIconEditor picker;
        PickerClick(Object panel, View.OnClickListener original) {
            this.panel = new java.lang.ref.WeakReference<>(panel); this.original = original;
        }
        @Override public void onClick(View view) {
            if (!enabled()) { if (original != null) original.onClick(view); return; }
            Object host = panel.get();
            if (host == null) return;
            try {
                Dialog dialog = (Dialog) XposedHelpers.getObjectField(host, "mDialogView");
                if (dialog == null || !dialog.isShowing()) return;
                dismiss();
                Context context = dialog.getContext();
                android.view.inputmethod.InputMethodManager keyboard = context.getSystemService(android.view.inputmethod.InputMethodManager.class);
                if (keyboard != null) keyboard.hideSoftInputFromWindow(view.getWindowToken(), 0);
                String pkg = (String) XposedHelpers.getObjectField(host, "mOriginPackageName");
                String component = (String) XposedHelpers.getObjectField(host, "mOriginComponentName");
                if (component != null && component.startsWith(".")) component = pkg + component;
                Object removeFile = XposedHelpers.getObjectField(host, "mNeedRemoveFile");
                Bundle result = (Bundle) XposedHelpers.getObjectField(host, "mLastIconChooseResult");
                // Keep the native edit dialog open underneath. Back simply cancels picking.
                Context pageContext = (Context) XposedHelpers.callMethod(host, "requireContext");
                picker = new LauncherIconEditor(pageContext, new ColorOsIconPackCatalog(),
                        (message, error) -> log(message + ": " + error), new LauncherIconEditor.FileChooser() {
                            @Override public void choose(java.util.function.Consumer<android.net.Uri> result) {
                                android.app.Activity activity = (android.app.Activity) XposedHelpers.callMethod(host, "requireActivity");
                                LauncherIconFileChooser.open(activity, this, result);
                            }
                            @Override public void cancel() { LauncherIconFileChooser.cancel(this); }
                        });
                picker.show(pkg + "/" + component, result.getString("chosse_icon_pack_name"), (pack, entry, bitmap) -> {
                    Object current = panel.get();
                    if (!enabled() || current == null || !dialog.isShowing()) return;
                    BitmapDrawable drawable = new BitmapDrawable(context.getResources(), bitmap);
                    XposedHelpers.setObjectField(current, "mPreviewDrawable", drawable);
                    ImageView preview = (ImageView) XposedHelpers.getObjectField(current, "mPreviewImage");
                    preview.setBackground(drawable);
                    ((AtomicBoolean) removeFile).set(false);
                    try {
                        String[] source = ColorOsSystemThemeCatalog.PACK.equals(pack)
                                ? ColorOsSystemThemeCatalog.nativeSource(context, entry) : new String[]{pack, entry};
                        result.putString("chosse_icon_pack_name", source[0]);
                        result.putString("choose_drawable_res_name", source[1]);
                    } catch (Exception error) {
                        log("Cannot resolve system theme icon metadata: " + error);
                        result.putString("chosse_icon_pack_name", pack);
                        result.putString("choose_drawable_res_name", entry);
                    }
                });
            } catch (Throwable error) {
                log("Cannot open native panel icon picker: " + error);
                if (original != null) original.onClick(view);
            }
        }
        void dismiss() { if (picker != null) { picker.dismiss(); picker = null; } }
        void restore() {
            dismiss();
            Object host = panel.get();
            if (host == null) return;
            try {
                if (XposedHelpers.getObjectField(host, "mChangeIconClickListener") != this) return;
                XposedHelpers.setObjectField(host, "mChangeIconClickListener", original);
                Dialog dialog = (Dialog) XposedHelpers.getObjectField(host, "mDialogView");
                if (dialog == null) return;
                Context context = dialog.getContext();
                for (String name : new String[]{"edit_icon", "edit_icon_button"}) {
                    int id = context.getResources().getIdentifier(name, "id", context.getPackageName());
                    View target = dialog.findViewById(id);
                    if (target != null) target.setOnClickListener(original);
                }
            } catch (Throwable error) { log("Cannot restore native icon picker: " + error); }
        }
    }
    static void onSettingsSnapshotPublished(Map<String, Integer> settings) {
        if (!active || settings.getOrDefault(KEY, 0) == 1) return;
        MAIN.post(() -> { for (java.lang.ref.WeakReference<PickerClick> ref : new ArrayList<>(PANELS.values())) {
                PickerClick click = ref.get(); if (click != null) click.dismiss();
            } });
    }
    static void cleanup() {
        active = false;
        LauncherIconFileChooser.cleanup();
        MAIN.removeCallbacksAndMessages(null);
        MAIN.post(() -> {
            for (java.lang.ref.WeakReference<PickerClick> ref : new ArrayList<>(PANELS.values())) {
                PickerClick click = ref.get(); if (click != null) click.restore();
            }
            PANELS.clear();
        });
    }
    private LauncherIconEditHooks() {}
}
