package com.nexabank.auth;

import com.nexabank.common.ApiException;

/** Indian mobile numbers, stored as "+91 98765 43210". */
public final class Phones {

    private Phones() {
    }

    /** Normalizes or throws a field error. */
    public static String require(String field, String raw) {
        String phone = normalize(raw);
        if (phone == null) {
            throw invalid(field);
        }
        return phone;
    }

    /** The stored form of whatever was typed; null if it can't be a mobile number (never throws). */
    public static String normalize(String raw) {
        if (raw == null || raw.length() > 32) {
            return null;
        }
        String digits = raw.replaceAll("[\\s()-]", "");
        if (digits.startsWith("+91")) {
            digits = digits.substring(3);
        } else if (digits.startsWith("0091")) {
            digits = digits.substring(4);
        } else if (digits.length() == 11 && digits.startsWith("0")) {
            digits = digits.substring(1);
        } else if (digits.length() == 12 && digits.startsWith("91")) {
            digits = digits.substring(2);
        }
        if (!digits.matches("[6-9][0-9]{9}")) {
            return null;
        }
        return "+91 " + digits.substring(0, 5) + " " + digits.substring(5);
    }

    private static ApiException invalid(String field) {
        return ApiException.invalidField(field, "Enter a valid 10-digit Indian mobile number.");
    }
}
