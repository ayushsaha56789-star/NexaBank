package com.nexabank.cards;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.random.RandomGenerator;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Card numbers, expiry dates and CVVs.
 *
 * <p>A card number (PAN) is 16 digits that pass the Luhn check, start with the network's prefix
 * and end in the card's last four digits. Only the PAN is stored, encrypted. The CVV is never
 * stored: it is derived from the PAN and expiry with a server key, so revealing it twice gives the
 * same three digits, and a replacement card gets a new one.
 */
public final class CardNumbers {

    public static final int LENGTH = 16;
    /** A new card is valid for this many years. */
    public static final int VALID_YEARS = 5;

    private static final DateTimeFormatter EXPIRY = DateTimeFormatter.ofPattern("MM/yy");
    private static final String HMAC = "HmacSHA256";

    private CardNumbers() {
    }

    /** A new PAN for {@code network} ("visa", "mastercard" or "rupay") with random last four digits. */
    public static String newPan(String network, RandomGenerator random) {
        return newPan(network, newLast4(random, null), random);
    }

    /**
     * A new PAN for {@code network} that ends in {@code last4}. The demo cards keep the last four
     * digits the app shows (4417, 8023, 1290).
     */
    public static String newPan(String network, String last4, RandomGenerator random) {
        Objects.requireNonNull(random, "random");
        if (last4 == null || !last4.matches("\\d{4}")) {
            throw new IllegalArgumentException("last4 must be four digits");
        }
        StringBuilder pan = new StringBuilder(LENGTH).append(prefix(network, random));
        // Random digits up to the 12th, which is set last so the whole number passes Luhn.
        while (pan.length() < LENGTH - 5) {
            pan.append((char) ('0' + random.nextInt(10)));
        }
        pan.append('0').append(last4);
        // The 12th digit is 5th from the right, which Luhn does not double, so it adds as itself.
        int fix = (10 - luhnSum(pan) % 10) % 10;
        pan.setCharAt(LENGTH - 5, (char) ('0' + fix));
        return pan.toString();
    }

    /**
     * Four random digits from 1000 to 9999, as the app makes them, never equal to {@code other}
     * (the old card's, when replacing one; null for none).
     */
    public static String newLast4(RandomGenerator random, String other) {
        String last4;
        do {
            last4 = Integer.toString(1000 + random.nextInt(9000));
        } while (last4.equals(other));
        return last4;
    }

    /** True if {@code digits} is all digits and passes the Luhn check. */
    public static boolean isLuhnValid(CharSequence digits) {
        if (digits == null || digits.isEmpty()) {
            return false;
        }
        for (int i = 0; i < digits.length(); i++) {
            if (digits.charAt(i) < '0' || digits.charAt(i) > '9') {
                return false;
            }
        }
        return luhnSum(digits) % 10 == 0;
    }

    /** The network a PAN made here belongs to, from its first digits. */
    public static String networkOf(String pan) {
        if (pan.startsWith("4")) {
            return "visa";
        }
        if (pan.matches("5[1-5].*")) {
            return "mastercard";
        }
        if (pan.startsWith("60") || pan.startsWith("65")) {
            return "rupay";
        }
        throw new IllegalArgumentException("Unknown card network");
    }

    public static String last4(String pan) {
        return pan.substring(pan.length() - 4);
    }

    /** "MM/YY" for a card issued on {@code issuedOn} (today in India): the same month, five years on. */
    public static String expiry(LocalDate issuedOn) {
        return issuedOn.plusYears(VALID_YEARS).format(EXPIRY);
    }

    /**
     * The card's CVV: HMAC-SHA256 of {@code pan + "|" + expiry} under {@code key}, its first four
     * bytes read as an unsigned big-endian number, modulo 1000, as three digits.
     *
     * @param key the server's CVV key (32 random bytes); never stored with the card
     */
    public static String cvv(byte[] key, String pan, String expiry) {
        if (key == null || key.length == 0) {
            throw new IllegalArgumentException("The CVV key is missing");
        }
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(key, HMAC));
            byte[] digest = mac.doFinal((pan + "|" + expiry).getBytes(StandardCharsets.UTF_8));
            long first4 = ((digest[0] & 0xFFL) << 24) | ((digest[1] & 0xFFL) << 16)
                    | ((digest[2] & 0xFFL) << 8) | (digest[3] & 0xFFL);
            return String.format("%03d", first4 % 1000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    private static String prefix(String network, RandomGenerator random) {
        return switch (network == null ? "" : network) {
            case "visa" -> "4";
            case "mastercard" -> "5" + (1 + random.nextInt(5));
            case "rupay" -> random.nextBoolean() ? "60" : "65";
            default -> throw new IllegalArgumentException("Unknown card network: " + network);
        };
    }

    /** The Luhn sum: from the right, every second digit is doubled, and 9 is taken off results over 9. */
    private static int luhnSum(CharSequence digits) {
        int sum = 0;
        for (int i = digits.length() - 1, fromRight = 0; i >= 0; i--, fromRight++) {
            int d = digits.charAt(i) - '0';
            if (fromRight % 2 == 1) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
        }
        return sum;
    }
}
