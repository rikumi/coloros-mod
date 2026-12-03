package com.rikumi.colorosmod;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

public final class MonetBlackPaletteTest {
    private static void expect(List<MonetBlackPalette.Entry> entries, String name, String mode, int color) {
        long count = entries.stream().filter(entry -> entry.target().equals("android") && entry.name().equals(name)
                && Objects.equals(entry.configuration(), mode) && entry.value() == color).count();
        if (count != 1) throw new AssertionError(name + " " + mode);
    }

    public static void main(String[] args) throws Exception {
        for (String api : List.of("34", "35")) {
            var entries = MonetBlackPalette.read(Files.newBufferedReader(
                    Path.of("app/src/main/assets/monet/tuned-oled-black-" + api + ".tsv")));
            for (String mode : new String[]{null, "night", "notnight"}) {
                expect(entries, "system_surface_container_highest_dark", mode, 0xFF000000);
                expect(entries, "system_surface_container_highest_light", mode, 0xFFECECEC);
            }
            expect(entries, "system_neutral1_900", null, 0xFF1A1B1F);
            expect(entries, "system_neutral1_900", "night", 0xFF000000);
        }
        System.out.println("Monet palette tests passed");
    }
}
