package com.rikumi.colorosmod.hooks;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.*;
import java.io.*;
import java.util.*;

/** Enumerates only shipped default-theme assets, including icons for absent applications. */
final class ColorOsSystemThemeCatalog {
    static final String PACK = "coloros-system-theme";
    static final String ORIGINAL = "original-app:";
    private static volatile Map<String, SystemThemeIconFiles.Icon> icons;

    static List<ColorOsIconPackCatalog.Entry> entries(Context context) throws IOException {
        Map<String, SystemThemeIconFiles.Icon> loaded = SystemThemeIconFiles.scan(
                new File("/my_product/media/theme/uxicons/hdpi/"));
        icons = loaded;
        ArrayList<ColorOsIconPackCatalog.Entry> result = new ArrayList<>();
        for (SystemThemeIconFiles.Icon icon : loaded.values()) result.add(new ColorOsIconPackCatalog.Entry(
                icon.name(), icon.name(), icon.packageName() == null ? List.of() : List.of(icon.packageName())));
        return result;
    }

    static Drawable drawable(Context context, String name) throws IOException {
        if (name.startsWith(ORIGINAL)) {
            android.content.ComponentName component = android.content.ComponentName.unflattenFromString(name.substring(ORIGINAL.length()));
            if (component == null) throw new FileNotFoundException(name);
            try {
                android.content.pm.ActivityInfo activity = context.getPackageManager().getActivityInfo(component, 0);
                int icon = activity.getIconResource();
                if (icon == 0) throw new FileNotFoundException(name);
                // Read the APK resource directly; PackageItemInfo.loadIcon and UX
                // loaders can replace it with the current pack or a saved edit.
                return context.getPackageManager().getResourcesForApplication(activity.applicationInfo).getDrawable(icon, null);
            } catch (android.content.pm.PackageManager.NameNotFoundException error) {
                throw new FileNotFoundException(name);
            }
        }
        Map<String, SystemThemeIconFiles.Icon> index = icons;
        if (index == null) { entries(context); index = icons; }
        SystemThemeIconFiles.Icon icon = index.get(name);
        if (icon == null) throw new FileNotFoundException(name);
        return new LayerDrawable(new Drawable[]{read(context, icon.background()), read(context, icon.foreground())});
    }
    static Bitmap bitmap(Context context, String name, int size) throws IOException {
        if (name.startsWith(ORIGINAL)) return ColorOsIconPackCatalog.render(drawable(context, name), size);
        Map<String, SystemThemeIconFiles.Icon> index = icons;
        if (index == null) { entries(context); index = icons; }
        SystemThemeIconFiles.Icon icon = index.get(name);
        if (icon == null) throw new FileNotFoundException(name);
        Bitmap result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(result);
        Drawable background = read(context, icon.background()), foreground = read(context, icon.foreground());
        background.setBounds(0, 0, size, size); background.draw(canvas);
        // Keep the same foreground size before either system or icon-pack masking.
        int inset = Math.round(size * .05f);
        foreground.setBounds(inset, inset, size - inset, size - inset); foreground.draw(canvas);
        return result;
    }
    private static Drawable read(Context context, SystemThemeIconFiles.Source source) throws IOException {
        try (InputStream input = source.open()) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inDensity = source.density();
            options.inTargetDensity = context.getResources().getDisplayMetrics().densityDpi;
            Bitmap bitmap = BitmapFactory.decodeStream(input, null, options);
            if (bitmap == null) throw new IOException("Cannot decode system theme icon: " + source.file());
            return new BitmapDrawable(context.getResources(), bitmap);
        }
    }
    // Native save persists the rendered PNG; these fields identify its theme asset.
    static String[] nativeSource(Context context, String name) { return new String[]{PACK, name}; }
    private ColorOsSystemThemeCatalog() {}
}
