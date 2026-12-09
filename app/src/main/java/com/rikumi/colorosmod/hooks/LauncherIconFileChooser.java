package com.rikumi.colorosmod.hooks;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import java.util.function.Consumer;
import com.rikumi.colorosmod.xposed.*;

/** SAF result routing for the existing native edit Activity. */
final class LauncherIconFileChooser {
    private static final int REQUEST = 0x4349;
    private record Request(Activity activity, Object token, Consumer<Uri> result) {}
    private static Request pending;
    private static boolean active;

    static void hook(XC_LoadPackage.LoadPackageParam lp) {
        Class<?> activity = XposedHelpers.findClass("com.android.launcher3.appedit.AppEditActivity", lp.classLoader);
        active = true;
        for (java.lang.reflect.Method method : activity.getDeclaredMethods())
            if (method.getName().equals("onStop")) XposedBridge.deoptimize(method);
        // AppEditActivity.onStop calls finish. Preserve it only for our pending
        // SAF request, while still allowing the normal superclass lifecycle.
        XposedBridge.hookAllMethods(activity, "finish", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (active && pending != null && pending.activity == p.thisObject) p.setResult(null);
            }
        });
        XposedHelpers.findAndHookMethod(activity, "onActivityResult", int.class, int.class, Intent.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Request request = pending;
                if (!active || request == null || request.activity != p.thisObject || (int) p.args[0] != REQUEST) return;
                pending = null;
                Intent data = (Intent) p.args[2];
                request.result.accept((int) p.args[1] == Activity.RESULT_OK && data != null ? data.getData() : null);
            }
        });
    }
    static void open(Activity activity, Object token, Consumer<Uri> result) {
        if (!active || pending != null || activity.isFinishing() || activity.isDestroyed())
            throw new IllegalStateException("Icon file chooser unavailable");
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        pending = new Request(activity, token, result);
        try { activity.startActivityForResult(intent, REQUEST); }
        catch (RuntimeException error) { pending = null; throw error; }
    }
    static void cancel(Object token) { if (pending != null && pending.token == token) pending = null; }
    static void cleanup() { active = false; pending = null; }
    private LauncherIconFileChooser() {}
}
