package com.rikumi.colorosmod.hooks;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.ColorDrawable;
import java.lang.reflect.Field;

/** Clips unmasked picker icons to the live system UX icon shape. */
final class ColorOsSystemIconShape {
    static Bitmap apply(Context context, Bitmap bitmap, int size) {
        Path path = null;
        try {
            Class<?> loader = context.getClassLoader().loadClass("android.app.OplusUXIconLoader");
            Field field = loader.getDeclaredField("sIconConfig"); field.setAccessible(true);
            Object config = field.get(null);
            Path configured = (Path) config.getClass().getMethod("getShapePath").invoke(config);
            if (configured != null && !configured.isEmpty()) {
                path = new Path(configured);
                Matrix scale = new Matrix(); scale.setScale(size / 150f, size / 150f);
                path.transform(scale);
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {}
        if (path == null) {
            AdaptiveIconDrawable icon = new AdaptiveIconDrawable(new ColorDrawable(Color.WHITE), null);
            icon.setBounds(0, 0, size, size);
            path = new Path(icon.getIconMask());
        }
        Bitmap result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        result.setDensity(bitmap.getDensity());
        Canvas canvas = new Canvas(result);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        paint.setColor(Color.WHITE); canvas.drawPath(path, paint);
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        canvas.drawBitmap(bitmap, null, new Rect(0, 0, size, size), paint);
        return result;
    }
    private ColorOsSystemIconShape() {}
}
