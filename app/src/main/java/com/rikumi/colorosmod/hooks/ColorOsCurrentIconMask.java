package com.rikumi.colorosmod.hooks;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.util.Xml;
import java.io.InputStream;
import org.xmlpull.v1.XmlPullParser;

/** Uses the active ColorOS icon pack's appfilter composition layers. */
final class ColorOsCurrentIconMask {
    static Bitmap apply(Context context, Bitmap base, int size, String pack) throws Exception {
        Resources resources = context.getPackageManager().getResourcesForApplication(pack);
        int id = resources.getIdentifier("appfilter", "xml", pack);
        XmlPullParser parser;
        InputStream stream = null;
        if (id != 0) parser = resources.getXml(id);
        else {
            try { stream = resources.getAssets().open("appfilter.xml"); }
            catch (java.io.FileNotFoundException absent) { return base; }
            parser = Xml.newPullParser(); parser.setInput(stream, "UTF-8");
        }
        String back = null, mask = null, upon = null;
        float scale = 1f;
        try {
            for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                if (event != XmlPullParser.START_TAG) continue;
                String tag = parser.getName().toLowerCase(java.util.Locale.ROOT);
                if (tag.equals("scale")) {
                    String factor = parser.getAttributeValue(null, "factor");
                    if (factor != null) scale = Float.parseFloat(factor);
                } else if (tag.equals("iconback") || tag.equals("iconmask") || tag.equals("iconupon")) {
                    String image = parser.getAttributeValue(null, "img1");
                    if (image == null && parser.getAttributeCount() > 0) image = parser.getAttributeValue(0);
                    if (tag.equals("iconback")) back = image;
                    if (tag.equals("iconmask")) mask = image;
                    if (tag.equals("iconupon")) upon = image;
                }
            }
        } finally {
            if (stream != null) stream.close();
            if (parser instanceof android.content.res.XmlResourceParser xml) xml.close();
        }
        if (!Float.isFinite(scale) || scale <= 0f) scale = 1f;
        Bitmap foreground = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(foreground);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        float inset = size * (1f - scale) / 2f;
        canvas.drawBitmap(base, null, new RectF(inset, inset, size - inset, size - inset), paint);
        Bitmap maskBitmap = layer(resources, pack, mask, size);
        if (maskBitmap != null) {
            paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
            canvas.drawBitmap(maskBitmap, 0, 0, paint); paint.setXfermode(null);
        }
        Bitmap result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        canvas = new Canvas(result);
        Bitmap background = layer(resources, pack, back, size), overlay = layer(resources, pack, upon, size);
        if (background != null) canvas.drawBitmap(background, 0, 0, paint);
        canvas.drawBitmap(foreground, 0, 0, paint);
        if (overlay != null) canvas.drawBitmap(overlay, 0, 0, paint);
        return result;
    }
    private static Bitmap layer(Resources resources, String pack, String name, int size) {
        if (name == null) return null;
        name = ColorOsIconPackCatalog.resourceName(name);
        int id = resources.getIdentifier(name, "drawable", pack);
        if (id == 0) id = resources.getIdentifier(name, "mipmap", pack);
        if (id == 0) return null;
        Drawable drawable = resources.getDrawable(id, null);
        return ColorOsIconPackCatalog.render(drawable, size);
    }
    private ColorOsCurrentIconMask() {}
}
