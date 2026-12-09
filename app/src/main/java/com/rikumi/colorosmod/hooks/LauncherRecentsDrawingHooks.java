package com.rikumi.colorosmod.hooks;

import static com.rikumi.colorosmod.XposedInit.KEY_RECENTS_BG_TRANSPARENT_ENABLED;
import static com.rikumi.colorosmod.XposedInit.log;
import static com.rikumi.colorosmod.XposedInit.readBoolCached;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Build;
import android.view.View;

import com.rikumi.colorosmod.xposed.XC_LoadPackage;
import com.rikumi.colorosmod.xposed.XC_MethodHook;
import com.rikumi.colorosmod.xposed.XposedHelpers;

import java.lang.reflect.Field;

/** Recents drawing used by the ColorOS 17 Launcher after the thumbnail renderer changed. */
final class LauncherRecentsDrawingHooks {
    private static final String PATH_GENERATION = "colorosmod_recents_path_generation";
    private static final Paint BORDER = new Paint(Paint.ANTI_ALIAS_FLAG);
    static {
        BORDER.setStyle(Paint.Style.STROKE);
        BORDER.setColor(0x1AFFFFFF);
    }

    private LauncherRecentsDrawingHooks() {}

    static void hook(XC_LoadPackage.LoadPackageParam lp) {
        if (Build.VERSION.SDK_INT < 37) return;
        Class<?> thumbnail = XposedHelpers.findClassIfExists(
                "com.android.quickstep.views.OplusTaskThumbnailViewImpl", lp.classLoader);
        if (thumbnail != null) hookBorder(thumbnail);
    }

    private static boolean enabled() {
        return readBoolCached(KEY_RECENTS_BG_TRANSPARENT_ENABLED, false);
    }

    private static void hookBorder(Class<?> thumbnail) {
        try {
            try {
                XposedHelpers.findMethodDeclared(thumbnail, "drawOnCanvas", Canvas.class,
                        float.class, float.class, float.class, float.class, float.class);
                return; // The legacy renderer already draws its own module border.
            } catch (NoSuchMethodError missing) { }
            // Launcher 17.5.5 builds U0 in onDraw, then restores this transform before returning.
            Field path = thumbnail.getDeclaredField("U0");
            Field geometry = thumbnail.getSuperclass().getDeclaredField("z");
            Field insets = geometry.getType().getDeclaredField("d");
            Field scale = geometry.getType().getDeclaredField("f");
            if (path.getType() != Path.class || insets.getType() != RectF.class
                    || scale.getType() != float.class) return;
            path.setAccessible(true);
            geometry.setAccessible(true);
            insets.setAccessible(true);
            scale.setAccessible(true);
            XposedHelpers.findAndHookDeclaredMethod(thumbnail, "onDraw", Canvas.class,
                    new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                            if (!enabled()) return;
                            Path outline = (Path) path.get(p.thisObject);
                            p.setObjectExtra(PATH_GENERATION, outline.getGenerationId());
                        }

                        @Override protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                            if (p.hasThrowable() || !(p.getObjectExtra(PATH_GENERATION) instanceof Integer generation)) return;
                            Path outline = (Path) path.get(p.thisObject);
                            if (outline.isEmpty() || outline.getGenerationId() == generation) return;
                            Object bounds = geometry.get(p.thisObject);
                            RectF offsets = (RectF) insets.get(bounds);
                            float zoom = scale.getFloat(bounds);
                            if (!(zoom > 0f) || !Float.isFinite(zoom)) return;
                            View view = (View) p.thisObject;
                            Canvas canvas = (Canvas) p.args[0];
                            int saved = canvas.save();
                            try {
                                canvas.scale(zoom, zoom);
                                canvas.translate(offsets.left, offsets.top);
                                canvas.clipPath(outline);
                                BORDER.setStrokeWidth(2f * view.getResources().getDisplayMetrics().density / zoom);
                                canvas.drawPath(outline, BORDER);
                            } finally {
                                canvas.restoreToCount(saved);
                            }
                        }
                    });
            log("HOOK OK launcher recents thumbnail outline");
        } catch (NoSuchFieldException | NoSuchMethodError missing) {
            // Skip unknown thumbnail layouts.
        } catch (Throwable error) {
            log("HOOK FAIL launcher recents thumbnail outline: " + error);
        }
    }
}
