package com.nexabank.security;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Service;

import com.nexabank.cards.CardNumbers;
import com.nexabank.config.NexaProperties;

/**
 * The service's symmetric cryptography.
 *
 * <ul>
 *   <li>Field encryption (PAN, card numbers, payee account numbers): AES-256-GCM with a random
 *       96-bit IV. Stored as {@code <keyId>:<base64(iv || ciphertext || tag)>}. The associated
 *       data is the key id and a context naming where the value is stored (column and row id),
 *       so a ciphertext copied into another row or column fails to decrypt instead of reading as
 *       that row's value. The keyring holds old keys for decryption, so keys can be rotated
 *       without a data migration.
 *   <li>Keyed hashes (OTPs, MPIN pepper, lookups): HMAC-SHA256 under a server key, with a domain
 *       label so a hash made for one purpose is never valid for another.
 *   <li>Token digests (refresh and step-up tokens): SHA-256 of a 256-bit random value. The input
 *       is already high-entropy, so no key or slow hash is needed.
 *   <li>CVV derivation, as a card HSM would do it: never stored.
 * </ul>
 */
@Service
public class CryptoService {

    private static final String AES = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int MIN_KEY_BYTES = 32;

    private final SecureRandom random = new SecureRandom();
    private final Map<String, SecretKeySpec> fieldKeys;
    private final String activeKeyId;
    private final byte[] hmacKey;
    private final byte[] cvvKey;

    public CryptoService(NexaProperties props) {
        NexaProperties.Crypto c = props.crypto();
        this.fieldKeys = parseKeyring(c.fieldKeys());
        this.activeKeyId = c.activeFieldKey();
        if (!fieldKeys.containsKey(activeKeyId)) {
            throw new IllegalStateException("nexa.crypto.active-field-key '" + activeKeyId
                    + "' is not in nexa.crypto.field-keys");
        }
        this.hmacKey = decodeKey("nexa.crypto.hmac-key", c.hmacKey());
        this.cvvKey = decodeKey("nexa.crypto.cvv-key", c.cvvKey());
    }

    // ---- field encryption ---------------------------------------------------------------------

    /**
     * Encrypts {@code plaintext} for one place only, such as {@code "cards.pan_enc:" + cardId};
     * {@link #decrypt(String, String)} needs the same context.
     */
    public String encrypt(String plaintext, String context) {
        Objects.requireNonNull(context, "context");
        if (plaintext == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(AES);
            cipher.init(Cipher.ENCRYPT_MODE, fieldKeys.get(activeKeyId), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(activeKeyId, context));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array();
            return activeKeyId + ":" + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Field encryption failed", e);
        }
    }

    /** Decrypts a value made by {@link #encrypt(String, String)} with the same context. */
    public String decrypt(String stored, String context) {
        return open(stored, Objects.requireNonNull(context, "context"));
    }

    /**
     * Decrypts a value stored before schema version 6, when PAN and card numbers were encrypted
     * with the key id alone as associated data. Only the V6 migration reads that format; a value
     * made by {@link #encrypt(String, String)} doesn't decrypt here.
     */
    public String decryptUnbound(String stored) {
        return open(stored, null);
    }

    private String open(String stored, String context) {
        if (stored == null) {
            return null;
        }
        int colon = stored.indexOf(':');
        if (colon <= 0) {
            throw new IllegalStateException("Encrypted value has no key id");
        }
        String keyId = stored.substring(0, colon);
        SecretKeySpec key = fieldKeys.get(keyId);
        if (key == null) {
            throw new IllegalStateException("Encrypted value uses unknown key id " + keyId);
        }
        try {
            byte[] in = Base64.getDecoder().decode(stored.substring(colon + 1));
            if (in.length < IV_BYTES + TAG_BITS / 8) {
                throw new IllegalStateException("Encrypted value is truncated");
            }
            Cipher cipher = Cipher.getInstance(AES);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, in, 0, IV_BYTES));
            cipher.updateAAD(aad(keyId, context));
            byte[] pt = cipher.doFinal(in, IV_BYTES, in.length - IV_BYTES);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            // The context names the row (never the value): a bound value that fails here was changed
            // outside the API, copied from another row, or is under a key the keyring lacks.
            throw new IllegalStateException(
                    "Field decryption failed" + (context == null ? "" : " for " + context), e);
        }
    }

    /** Key id, NUL, context; or the key id alone, as values were stored before V6. */
    private static byte[] aad(String keyId, String context) {
        String aad = context == null ? keyId : keyId + "\u0000" + context;
        return aad.getBytes(StandardCharsets.UTF_8);
    }

    /** True if {@code stored} was encrypted under a key other than the active one. */
    public boolean needsReencryption(String stored) {
        return stored != null && !stored.startsWith(activeKeyId + ":");
    }

    // ---- keyed and plain hashes ----------------------------------------------------------------

    /** HMAC-SHA256 of {@code value} under the server key, for one {@code domain}; 64 hex chars. */
    public String hmacHex(String domain, String value) {
        return HexFormat.of().formatHex(hmac(hmacKey, domain + "\u0000" + value));
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Compares two strings in time that does not depend on where they differ. */
    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /** The card's three-digit CVV, derived from the PAN and expiry with the CVV key. */
    public String cvv(String pan, String expiry) {
        return CardNumbers.cvv(cvvKey.clone(), pan, expiry);
    }

    // ---- key parsing ---------------------------------------------------------------------------

    private static byte[] hmac(byte[] key, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static Map<String, SecretKeySpec> parseKeyring(String spec) {
        if (spec == null || spec.isBlank()) {
            throw new IllegalStateException("nexa.crypto.field-keys is not set");
        }
        Map<String, SecretKeySpec> keys = new LinkedHashMap<>();
        for (String entry : spec.split(",")) {
            String e = entry.trim();
            int colon = e.indexOf(':');
            if (colon <= 0) {
                throw new IllegalStateException("nexa.crypto.field-keys entries must be <id>:<base64>");
            }
            String id = e.substring(0, colon);
            if (!id.matches("[A-Za-z0-9]{1,8}")) {
                throw new IllegalStateException("nexa.crypto.field-keys key id must be 1-8 letters or digits");
            }
            byte[] raw = decodeKey("nexa.crypto.field-keys[" + id + "]", e.substring(colon + 1));
            if (raw.length != 32) {
                throw new IllegalStateException("nexa.crypto.field-keys[" + id + "] must be exactly 32 bytes (AES-256)");
            }
            if (keys.put(id, new SecretKeySpec(raw, "AES")) != null) {
                throw new IllegalStateException("nexa.crypto.field-keys has a duplicate key id " + id);
            }
        }
        return Map.copyOf(keys);
    }

    static byte[] decodeKey(String name, String base64) {
        if (base64 == null || base64.isBlank()) {
            throw new IllegalStateException(name + " is not set");
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(base64.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(name + " is not valid base64");
        }
        if (raw.length < MIN_KEY_BYTES) {
            throw new IllegalStateException(name + " must be at least " + MIN_KEY_BYTES + " bytes");
        }
        return raw;
    }
}
