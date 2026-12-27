package com.nexabank.security;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.nexabank.config.NexaProperties;

/** A {@link CryptoService} with fixed test-only keys, for tests that run without Spring. */
public final class TestCrypto {

    private TestCrypto() {
    }

    /** Keyring {@code t1}, active {@code t1}. */
    public static CryptoService create() {
        return create("t1:" + key("field t1"), "t1");
    }

    public static CryptoService create(String fieldKeys, String activeFieldKey) {
        NexaProperties props = mock(NexaProperties.class);
        when(props.crypto()).thenReturn(
                new NexaProperties.Crypto(fieldKeys, activeFieldKey, key("hmac"), key("cvv")));
        return new CryptoService(props);
    }

    /** {@code plaintext} as PAN and card numbers were stored before V6, under key {@code t1}. */
    public static String encryptUnbound(String plaintext) {
        return encryptUnbound("t1", "field t1", plaintext);
    }

    /**
     * {@code plaintext} in the format stored before V6: AES-GCM with the key id alone as
     * associated data, under the key {@link #key(String) key(keyLabel)} named {@code keyId}.
     */
    public static String encryptUnbound(String keyId, String keyLabel, String plaintext) {
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Base64.getDecoder().decode(key(keyLabel)), "AES"),
                    new GCMParameterSpec(128, iv));
            cipher.updateAAD(keyId.getBytes(StandardCharsets.UTF_8));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return keyId + ":" + Base64.getEncoder().encodeToString(
                    ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A 32-byte key, base64, derived from {@code label}; never use outside tests. */
    public static String key(String label) {
        String padded = String.format("%-32s", "TEST-ONLY " + label).substring(0, 32);
        return Base64.getEncoder().encodeToString(padded.getBytes(StandardCharsets.US_ASCII));
    }
}
