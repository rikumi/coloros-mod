package com.rikumi.colorosmod;

/** Parses cached ColorOS ARGB colors and Monet's RGB/ARGB seed strings. */
final class SystemAccentColors {
    static Integer parse(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.isEmpty()) return null;
        try {
            if (value.startsWith("#")) value = value.substring(1);
            else if (value.startsWith("0x") || value.startsWith("0X")) value = value.substring(2);
            else if (value.startsWith("-") || value.length() > 8) {
                long decimal = Long.parseLong(value);
                return decimal >= Integer.MIN_VALUE && decimal <= 0xffffffffL ? (int) decimal : null;
            }
            if (value.matches("[0-9a-fA-F]{6}")) return (int) (0xff000000L | Long.parseLong(value, 16));
            if (value.matches("[0-9a-fA-F]{8}")) return (int) Long.parseLong(value, 16);
        } catch (NumberFormatException ignored) {}
        return null;
    }
    private SystemAccentColors() {}
}
