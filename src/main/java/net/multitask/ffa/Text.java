package net.multitask.ffa;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/** Adventure helpers: legacy '&' codes (with &#rrggbb hex), plain text and JSON for /tellraw. */
public final class Text {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .build();

    private Text() {
    }

    public static Component parse(String input) {
        return LEGACY.deserialize(input == null ? "" : input);
    }

    /** Same as {@link #parse(String)} but italics are off unless explicitly enabled (item names/lore). */
    public static Component item(String input) {
        return parse(input).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    public static String json(Component component) {
        return GsonComponentSerializer.gson().serialize(component);
    }

    /** Replaces {key} placeholders. Pairs are key1, value1, key2, value2, ... */
    public static String replace(String input, String... pairs) {
        String out = input == null ? "" : input;
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            out = out.replace("{" + pairs[i] + "}", pairs[i + 1]);
        }
        return out;
    }

    /** 1234567 -> "1 234 567". */
    public static String number(long value) {
        return String.format(java.util.Locale.ROOT, "%,d", value).replace(',', ' ');
    }

    /** Seconds -> "5h 12m" / "12m". */
    public static String duration(long totalSeconds) {
        long minutes = Math.max(0, totalSeconds) / 60;
        long hours = minutes / 60;
        return hours > 0 ? hours + "h " + (minutes % 60) + "m" : minutes + "m";
    }

    public static String mmss(int totalSeconds) {
        int s = Math.max(0, totalSeconds);
        return String.format("%d:%02d", s / 60, s % 60);
    }
}
