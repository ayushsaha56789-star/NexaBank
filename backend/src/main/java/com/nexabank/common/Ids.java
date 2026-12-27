package com.nexabank.common;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Server-generated identifiers and random secrets.
 *
 * <p>Ids are a type prefix, an underscore and 20 base-32 characters (100 random bits), e.g.
 * {@code acc_k3v9q0...}. They are unguessable, so an id never leaks how many rows exist, but
 * access control never relies on that: every lookup is also scoped by the owner.
 */
public final class Ids {

    public static final String USER = "usr";
    public static final String ACCOUNT = "acc";
    public static final String TRANSACTION = "txn";
    public static final String PAYEE = "pay";
    public static final String CARD = "crd";
    public static final String BILLER = "bil";
    public static final String GOAL = "gol";
    public static final String NOTIFICATION = "ntf";
    public static final String SESSION = "ses";
    public static final String CHALLENGE = "chl";
    public static final String UPI_CONTACT = "upc";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] ALPHABET = "0123456789abcdefghjkmnpqrstvwxyz".toCharArray();
    private static final int ID_CHARS = 20;

    private Ids() {
    }

    public static String newId(String prefix) {
        char[] out = new char[ID_CHARS];
        for (int i = 0; i < ID_CHARS; i++) {
            out[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
        }
        return prefix + "_" + new String(out);
    }

    /** True if {@code id} looks like a server id of this type (prefix and length only). */
    public static boolean looksLike(String id, String prefix) {
        return id != null && id.length() == prefix.length() + 1 + ID_CHARS && id.startsWith(prefix + "_");
    }

    /** A URL-safe random secret of {@code bytes} random bytes (256 bits for 32). */
    public static String secret(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /** {@code n} random decimal digits, e.g. for a one-time passcode or a reference number. */
    public static String digits(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append((char) ('0' + RANDOM.nextInt(10)));
        }
        return sb.toString();
    }

    public static int randomInt(int bound) {
        return RANDOM.nextInt(bound);
    }
}
