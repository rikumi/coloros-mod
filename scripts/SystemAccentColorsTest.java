package com.rikumi.colorosmod;

public final class SystemAccentColorsTest {
    public static void main(String[] args) {
        expect(0xff8c909f, "#ff8c909f"); // Value read from the ColorOS 17 phone.
        expect(0xff8c909f, "FF8C909F");
        expect(0xff8c909f, "8C909F");
        expect(0xff8c909f, "0xFF8C909F");
        expect(0xff8c909f, Integer.toString(0xff8c909f));
        expect(0xff8c909f, Long.toString(0xff8c909fL));
        for (String invalid : new String[]{null, "", "null", "#invalid", "com.android.theme.blue", "9999999999999999999999"})
            if (SystemAccentColors.parse(invalid) != null) throw new AssertionError("Invalid color: " + invalid);
        System.out.println("ColorOS cached/Monet RGB, ARGB and numeric color parsing passed");
    }
    private static void expect(int color, String value) {
        Integer actual = SystemAccentColors.parse(value);
        if (actual == null || actual != color) throw new AssertionError(value);
    }
}
