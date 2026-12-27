package com.nexabank.security;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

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

    /** A 32-byte key, base64, derived from {@code label}; never use outside tests. */
    public static String key(String label) {
        String padded = String.format("%-32s", "TEST-ONLY " + label).substring(0, 32);
        return Base64.getEncoder().encodeToString(padded.getBytes(StandardCharsets.US_ASCII));
    }
}
