package com.rikumi.colorosmod.hooks;

import java.util.List;
import java.util.Set;

/** Run with compiled debug classes and the SDK android.jar on the classpath. */
public final class LauncherIconPackCatalogTest {
    public static void main(String[] args) {
        var entries = List.of(
                new ColorOsIconPackCatalog.Entry("main", "Main", List.of("example.app/example.app.Main")),
                new ColorOsIconPackCatalog.Entry("other", "Other", List.of("example.app/example.app.Other")),
                new ColorOsIconPackCatalog.Entry("unrelated", "Unrelated", List.of("another.app/another.app.Main")));
        expect(Set.of("main"), ColorOsIconPackCatalog.matching(entries, "ComponentInfo{example.app/.Main}"));
        expect(Set.of("main", "other"), ColorOsIconPackCatalog.matching(entries, "example.app/.Unmapped"));
        expect(Set.of(), ColorOsIconPackCatalog.matching(entries, "missing.app/.Main"));
        expect(Set.of(), ColorOsIconPackCatalog.matching(entries, null));
        var fallback = List.of(new ColorOsIconPackCatalog.Entry("example_app_example_app_main", "App"));
        expect(Set.of("example_app_example_app_main"), ColorOsIconPackCatalog.matching(fallback, "example.app/.Main"));
        if (!new ColorOsIconPackCatalog.Entry("weather_sun", "天气").matches("天气")) throw new AssertionError("Localized search");
        if (!new ColorOsIconPackCatalog.Entry("Weather_Sun", "天气").matches("weather")) throw new AssertionError("Drawable search");
        if (!"app_icon".equals(ColorOsIconPackCatalog.resourceName("@drawable/app_icon"))) throw new AssertionError("Resource reference");
        System.out.println("Launcher icon pack matching and search tests passed");
    }
    private static void expect(Set<String> expected, Set<String> actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
