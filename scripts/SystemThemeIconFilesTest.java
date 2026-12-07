package com.rikumi.colorosmod.hooks;

import java.nio.file.*;
import java.io.*;

public final class SystemThemeIconFilesTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of("/private/tmp"), "rec-theme-test-");
        write(root, "com.absent.app/recfg.png", "foreground");
        write(root, "com.absent.app/recbg.png", "background");
        write(root, "com.absent.app/meow.png", "ignore");
        write(root, "com.absent.app/rect_fg.png", "ignore");
        write(root, "com.partial.app/recfg.png", "partial");
        write(root, "com.other.app/rect_fg.png", "other");
        write(root, "com.other.app/rect_bg.png", "other");
        write(root, "nested/com.nested.app/recfg.png", "ignore nested collection");
        write(root, "nested/com.nested.app/recbg.png", "ignore nested collection");
        write(root, "dialer_com.android.contacts/recfg.png", "dialer foreground");
        write(root, "dialer_com.android.contacts/recbg.png", "dialer background");
        var icons = SystemThemeIconFiles.scan(root.toFile());
        if (icons.size() != 2) throw new AssertionError(icons.keySet());
        var icon = icons.get("com.absent.app");
        try (InputStream input = icon.foreground().open()) {
            if (!new String(input.readAllBytes()).equals("foreground")) throw new AssertionError("foreground");
        }
        try (InputStream input = icon.background().open()) {
            if (!new String(input.readAllBytes()).equals("background")) throw new AssertionError("background");
        }
        if (icon.foreground().density() != 240) throw new AssertionError("hdpi density");
        if (!icons.get("dialer_com.android.contacts").packageName().equals("com.android.contacts"))
            throw new AssertionError("dialer mapping");
        if (!SystemThemeIconFiles.scan(root.resolve("missing").toFile()).isEmpty()) throw new AssertionError("no fallback");
        System.out.println("recbg/recfg pairs: composition sources, hdpi density, partial/other/nested exclusion passed");
    }
    private static void write(Path root, String name, String contents) throws IOException {
        Path file = root.resolve(name); Files.createDirectories(file.getParent()); Files.writeString(file, contents);
    }
}
