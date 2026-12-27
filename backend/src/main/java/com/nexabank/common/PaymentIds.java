package com.nexabank.common;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Validation for what identifies the other side of a payment: IFSC, account number, UPI id, beneficiary name. */
public final class PaymentIds {

    private static final Pattern IFSC = Pattern.compile("^[A-Z]{4}0[A-Z0-9]{6}$");
    private static final Pattern ACCOUNT = Pattern.compile("^\\d{9,18}$");
    /** handle@psp, as the app accepts it; at most 64 characters (the column). */
    private static final Pattern UPI = Pattern.compile("^[a-z0-9._-]{2,}@[a-z]{2,}$");
    /** Letters in any script, digits for business names, and the punctuation names use. */
    private static final Pattern NAME = Pattern.compile("^\\p{L}[\\p{L}\\p{M}\\p{N} .,'’&()/-]*$");

    public static final int NAME_MAX = 80;
    public static final int UPI_MAX = 64;

    private PaymentIds() {
    }

    public static String ifsc(String field, String raw) {
        String v = raw == null ? "" : raw.strip().toUpperCase(Locale.ROOT);
        if (!IFSC.matcher(v).matches()) {
            throw ApiException.invalidField(field, "IFSC has 11 characters, like HDFC0000000.");
        }
        return v;
    }

    public static String accountNumber(String field, String raw) {
        String v = raw == null ? "" : raw.replace(" ", "");
        if (!ACCOUNT.matcher(v).matches()) {
            throw ApiException.invalidField(field, "Account numbers have 9–18 digits.");
        }
        return v;
    }

    /** A UPI id, lower-cased. Required. */
    public static String upiId(String field, String raw) {
        String v = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if (v.length() > UPI_MAX || !UPI.matcher(v).matches()) {
            throw ApiException.invalidField(field, "Enter a valid UPI ID, like name@bank.");
        }
        return v;
    }

    /** As {@link #upiId}, but blank is null. */
    public static String optionalUpiId(String field, String raw) {
        return raw == null || raw.isBlank() ? null : upiId(field, raw);
    }

    /** A beneficiary's name as per bank records: 3 to 80 characters. */
    public static String beneficiaryName(String field, String raw) {
        String v = Text.clean(raw == null ? "" : Normalizer.normalize(raw, Normalizer.Form.NFC));
        if (v.length() < 3) {
            throw ApiException.invalidField(field, "Enter the name as per bank records.");
        }
        if (v.length() > NAME_MAX) {
            throw ApiException.invalidField(field, "Names can be at most " + NAME_MAX + " characters.");
        }
        if (!NAME.matcher(v).matches()) {
            throw ApiException.invalidField(field, "Use letters, digits, spaces and . , ' & ( ) / - only in the name.");
        }
        return v;
    }
}
