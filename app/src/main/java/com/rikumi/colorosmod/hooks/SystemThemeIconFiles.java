package com.rikumi.colorosmod.hooks;

import java.io.*;
import java.util.*;

/** Only the confirmed hdpi package/recbg.png + package/recfg.png layout. */
final class SystemThemeIconFiles {
    record Source(File file) {
        InputStream open() throws IOException { return new FileInputStream(file); }
        int density() { return 240; }
    }
    record Icon(String name, String packageName, Source foreground, Source background) {}

    static Map<String, Icon> scan(File root) {
        File[] packages = root.listFiles(File::isDirectory);
        if (packages == null) return Map.of();
        TreeMap<String, Icon> result = new TreeMap<>();
        for (File directory : packages) {
            File foreground = new File(directory, "recfg.png");
            File background = new File(directory, "recbg.png");
            // Partial pairs and every other style/layer are intentionally ignored.
            if (!foreground.isFile() || !background.isFile() || !foreground.canRead() || !background.canRead()) continue;
            String name = directory.getName();
            String pkg = name.startsWith("dialer_") ? name.substring(7) : name;
            result.put(name, new Icon(name, pkg, new Source(foreground), new Source(background)));
        }
        return Collections.unmodifiableMap(result);
    }
    private SystemThemeIconFiles() {}
}
