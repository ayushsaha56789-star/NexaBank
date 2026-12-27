package com.nexabank.auth;

import java.text.Normalizer;
import java.util.regex.Pattern;

import com.nexabank.common.ApiException;

/** Person names: letters (any script), spaces, apostrophes, hyphens and dots; 1-60 characters. */
public final class Names {

    private static final Pattern SHAPE = Pattern.compile("^\\p{L}[\\p{L}\\p{M} .'’-]*$");

    private Names() {
    }

    public static String require(String field, String raw, String label) {
        String n = clean(raw);
        if (n.isEmpty()) {
            throw ApiException.invalidField(field, "Enter your " + label + ".");
        }
        return check(field, n, label);
    }

    /** May be empty (single-name customers); otherwise the same rules. */
    public static String optional(String field, String raw, String label) {
        String n = clean(raw);
        return n.isEmpty() ? "" : check(field, n, label);
    }

    private static String check(String field, String n, String label) {
        if (n.length() > 60) {
            throw ApiException.invalidField(field, "Your " + label + " can be at most 60 characters.");
        }
        if (!SHAPE.matcher(n).matches()) {
            throw ApiException.invalidField(field, "Use letters, spaces, apostrophes and hyphens only in your " + label + ".");
        }
        return n;
    }

    private static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        return Normalizer.normalize(raw, Normalizer.Form.NFC).strip().replaceAll("\\s+", " ");
    }
}
