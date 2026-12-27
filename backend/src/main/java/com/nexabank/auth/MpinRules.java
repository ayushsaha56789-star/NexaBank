package com.nexabank.auth;

import java.util.Set;

import com.nexabank.common.ApiException;

/** MPIN shape (exactly 4 digits) and, for a new MPIN, a refusal of easily guessed ones. */
public final class MpinRules {

    private static final Set<String> COMMON = Set.of(
            "1004", "2000", "2001", "2580", "0852", "1990", "1991", "1992", "1993", "1994", "1995",
            "1996", "1997", "1998", "1999", "2468", "1357", "6969", "4200", "1984");

    private MpinRules() {
    }

    public static String require(String field, String mpin) {
        if (mpin == null || !mpin.matches("[0-9]{4}")) {
            throw ApiException.invalidField(field, "Enter your 4-digit MPIN.");
        }
        return mpin;
    }

    public static String requireNew(String field, String mpin) {
        if (mpin == null || !mpin.matches("[0-9]{4}")) {
            throw ApiException.invalidField(field, "Your MPIN must be 4 digits.");
        }
        if (isTrivial(mpin)) {
            throw ApiException.invalidField(field,
                    "That MPIN is too easy to guess. Avoid repeated or sequential digits.");
        }
        return mpin;
    }

    /** 1111, 1234, 4321, 1212, 1122, 2580 and other well-known PINs. */
    static boolean isTrivial(String pin) {
        char[] d = pin.toCharArray();
        boolean same = d[0] == d[1] && d[1] == d[2] && d[2] == d[3];
        boolean up = true;
        boolean down = true;
        for (int i = 1; i < 4; i++) {
            up &= (d[i] - d[i - 1] + 10) % 10 == 1;
            down &= (d[i - 1] - d[i] + 10) % 10 == 1;
        }
        boolean abab = d[0] == d[2] && d[1] == d[3];
        boolean aabb = d[0] == d[1] && d[2] == d[3];
        boolean abba = d[0] == d[3] && d[1] == d[2];
        return same || up || down || abab || aabb || abba || COMMON.contains(pin);
    }
}
