package com.nexabank.auth;

import java.util.Locale;
import java.util.regex.Pattern;

import com.nexabank.common.ApiException;

/** Email addresses: one normal form (trimmed, lower case), ASCII only, a sane shape. */
public final class Emails {

    private static final Pattern SHAPE = Pattern.compile(
            "^[a-z0-9](?:[a-z0-9._%+'-]{0,62}[a-z0-9_%+'-])?@[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*\\.[a-z]{2,24}$");

    private Emails() {
    }

    /** The lookup form of whatever was typed; null if it can't be an email (never throws). */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String e = raw.strip().toLowerCase(Locale.ROOT);
        return e.length() <= 254 && SHAPE.matcher(e).matches() && !e.contains("..") ? e : null;
    }

    /** Normalizes or throws a field error. */
    public static String require(String field, String raw) {
        String e = normalize(raw);
        if (e == null) {
            throw ApiException.invalidField(field, "Enter a valid email address.");
        }
        return e;
    }
}
