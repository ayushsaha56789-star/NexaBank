package com.nexabank.common;

/** Masks personal data for display to staff, in audit details and in OTP destinations. */
public final class Masking {

    private Masking() {
    }

    /** "aarav.sharma@example.com" becomes "aa•••••••••@example.com". */
    public static String email(String email) {
        if (email == null) {
            return null;
        }
        int at = email.indexOf('@');
        if (at <= 0) {
            return "•••";
        }
        String local = email.substring(0, at);
        String keep = local.length() <= 2 ? local.substring(0, 1) : local.substring(0, 2);
        return keep + "•".repeat(Math.max(3, local.length() - keep.length())) + email.substring(at);
    }

    /** "+91 98765 43210" becomes "+91 ••••• •3210". */
    public static String phone(String phone) {
        if (phone == null) {
            return null;
        }
        String digits = phone.replaceAll("\\D", "");
        if (digits.length() < 4) {
            return "•••";
        }
        return "+91 ••••• •" + digits.substring(digits.length() - 4);
    }

    /** Tax id (PAN) "ABCDE1234F" becomes "ABCXXXX34F". */
    public static String pan(String pan) {
        if (pan == null || pan.length() != 10) {
            return pan == null ? null : "XXXXXXXXXX";
        }
        return pan.substring(0, 3) + "XXXX" + pan.substring(7);
    }

    /** Account number to its last four digits: "XXXXXXXXXX4821". */
    public static String accountNumber(String number) {
        if (number == null || number.length() <= 4) {
            return number;
        }
        return "X".repeat(number.length() - 4) + number.substring(number.length() - 4);
    }
}
