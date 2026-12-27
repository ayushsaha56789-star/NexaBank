package com.nexabank.common;

import java.text.Normalizer;

/**
 * Free text that is stored and shown back: payment notes, payee nicknames, add-money sources,
 * journal titles. Control characters and bidirectional overrides (which can make "evil.com" read
 * as "moc.live") are removed, whitespace is collapsed, and the text is NFC-normalized.
 */
public final class Text {

    private Text() {
    }

    /** Cleans {@code raw}; null stays null. Never throws. */
    public static String clean(String raw) {
        if (raw == null) {
            return null;
        }
        String s = Normalizer.normalize(raw, Normalizer.Form.NFC);
        StringBuilder out = new StringBuilder(s.length());
        boolean space = false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                space = !out.isEmpty();
                continue;
            }
            if (Character.isISOControl(cp) || isFormatting(cp)) {
                continue;
            }
            if (space) {
                out.append(' ');
                space = false;
            }
            out.appendCodePoint(cp);
        }
        return out.toString();
    }

    /** Cleans and cuts to at most {@code max} characters, for server-built text such as titles. */
    public static String fit(String raw, int max) {
        String s = clean(raw);
        if (s == null || s.length() <= max) {
            return s;
        }
        int end = max;
        if (Character.isHighSurrogate(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end).strip();
    }

    /**
     * Optional user input: cleaned, blank becomes null, longer than {@code max} is a 400 on
     * {@code field} (never silently cut).
     */
    public static String optional(String field, String raw, int max, String label) {
        String s = clean(raw);
        if (s == null || s.isEmpty()) {
            return null;
        }
        if (s.length() > max) {
            throw ApiException.invalidField(field, label + " can be at most " + max + " characters.");
        }
        return s;
    }

    /** Required user input: as {@link #optional}, and blank is a 400. */
    public static String require(String field, String raw, int max, String label) {
        String s = optional(field, raw, max, label);
        if (s == null) {
            throw ApiException.invalidField(field, "Enter " + article(label) + label.toLowerCase(java.util.Locale.ROOT) + ".");
        }
        return s;
    }

    private static String article(String label) {
        return "aeiouAEIOU".indexOf(label.charAt(0)) >= 0 ? "an " : "a ";
    }

    private static boolean isFormatting(int cp) {
        int type = Character.getType(cp);
        return type == Character.FORMAT // includes LRM/RLM, bidi embeddings, overrides, isolates, ZWJ
                || type == Character.PRIVATE_USE
                || type == Character.SURROGATE
                || type == Character.UNASSIGNED;
    }
}
