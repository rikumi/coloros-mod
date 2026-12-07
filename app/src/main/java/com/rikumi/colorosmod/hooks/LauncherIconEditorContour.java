package com.rikumi.colorosmod.hooks;

import android.content.Context;
import android.database.ContentObserver;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import static com.rikumi.colorosmod.XposedInit.*;

final class LauncherIconEditorContour {
    private void observe(View host, Runnable redraw) {
        ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange) {
                redraw.run();
            }
        };
        View.OnAttachStateChangeListener lifecycle = new View.OnAttachStateChangeListener() {
            boolean registered;
            @Override public void onViewAttachedToWindow(View view) {
                if (registered) return;
                view.getContext().getContentResolver().registerContentObserver(com.rikumi.colorosmod.SettingsProvider.NOTIFY_URI, false, observer);
                registered = true; redraw.run();
            }
            @Override public void onViewDetachedFromWindow(View view) {
                if (registered) view.getContext().getContentResolver().unregisterContentObserver(observer);
                registered = false;
            }
        };
        host.addOnAttachStateChangeListener(lifecycle);
        if (host.isAttachedToWindow()) lifecycle.onViewAttachedToWindow(host);
    }

    ImageView image(Context context) {
        ImageView host = new ImageView(context) {
            Bitmap source, mask, shadow;
            int generation;
            float drawWidth, drawHeight;
            LauncherContourRenderer renderer;
            boolean failed;
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                if (!readBoolCached("launcher_icon_contour_enabled", false) || !canvas.isHardwareAccelerated()
                        || !(getDrawable() instanceof BitmapDrawable drawable)) return;
                Bitmap bitmap = drawable.getBitmap();
                RectF bounds = new RectF(drawable.getBounds());
                if (bounds.isEmpty() || bitmap.isRecycled()) return;
                int saved = canvas.save();
                try {
                    canvas.translate(getPaddingLeft(), getPaddingTop()); canvas.concat(getImageMatrix());
                    if (source != bitmap || generation != bitmap.getGenerationId()
                            || drawWidth != bounds.width() || drawHeight != bounds.height()) {
                        Bitmap readable = bitmap.getConfig() == Bitmap.Config.HARDWARE
                                ? bitmap.copy(Bitmap.Config.ARGB_8888, false) : bitmap;
                        Bitmap unscaled = readable;
                        int longest = Math.max(readable.getWidth(), readable.getHeight());
                        if (longest > 256) readable = Bitmap.createScaledBitmap(readable,
                                Math.max(1, readable.getWidth() * 256 / longest), Math.max(1, readable.getHeight() * 256 / longest), true);
                        if (unscaled != bitmap && unscaled != readable) unscaled.recycle();
                        int w = readable.getWidth(), h = readable.getHeight();
                        int[] pixels = new int[w*h];
                        readable.getPixels(pixels, 0, w, 0, 0, w, h);
                        float density = getResources().getDisplayMetrics().density;
                        Bitmap nextMask = Bitmap.createBitmap(IconContourPixels.mask(pixels, w, h,
                                2*density*w/bounds.width()), w, h, Bitmap.Config.ARGB_8888);
                        for (int i=0;i<pixels.length;i++) pixels[i]=(pixels[i]>>>24)>=64?0xff000000:0;
                        Bitmap nextShadow = Bitmap.createBitmap(IconInnerShadow.pixels(pixels, w, h,
                                3*density*w/bounds.width()), w, h, Bitmap.Config.ARGB_8888);
                        if (readable != bitmap) readable.recycle();
                        mask = nextMask; shadow = nextShadow;
                        source = bitmap; generation = bitmap.getGenerationId();
                        drawWidth = bounds.width(); drawHeight = bounds.height();
                    }
                    if (renderer == null) renderer = new LauncherContourRenderer(this);
                    Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                    paint.setAlpha(drawable.getAlpha());
                    canvas.drawBitmap(shadow, null, bounds, paint);
                    renderer.drawIcon(this, canvas, bounds, drawable.getAlpha()/255f, mask);
                } catch (Exception | LinkageError error) {
                    if (!failed) { failed = true; log("Cannot render editor icon contour: " + error); }
                } finally { canvas.restoreToCount(saved); }
            }
        };
        observe(host, host::invalidate); return host;
    }

}
