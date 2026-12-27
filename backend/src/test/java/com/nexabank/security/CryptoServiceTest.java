package com.nexabank.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

class CryptoServiceTest {

    private final CryptoService crypto = TestCrypto.create();

    @Test
    void encryptsWithAFreshIvEachTime() {
        String a = crypto.encrypt("50100234567890", "payees.account_enc:pay_1");
        String b = crypto.encrypt("50100234567890", "payees.account_enc:pay_1");

        assertThat(a).startsWith("t1:").isNotEqualTo(b).doesNotContain("50100234567890");
        assertThat(crypto.decrypt(a, "payees.account_enc:pay_1")).isEqualTo("50100234567890");
        assertThat(crypto.decrypt(b, "payees.account_enc:pay_1")).isEqualTo("50100234567890");
    }

    @Test
    void aValueBoundToOneContextDoesNotDecryptInAnother() {
        String stored = crypto.encrypt("50100234567890", "payees.account_enc:pay_1");

        // Copied onto another row, or read where no context is used.
        assertThatThrownBy(() -> crypto.decrypt(stored, "payees.account_enc:pay_2"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.decrypt(stored)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.decrypt(crypto.encrypt("50100234567890"), "payees.account_enc:pay_1"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anEmptyContextIsNotTheSameAsNone() {
        String empty = crypto.encrypt("ABCDE1234F", "");

        assertThat(crypto.decrypt(empty, "")).isEqualTo("ABCDE1234F");
        assertThatThrownBy(() -> crypto.decrypt(empty)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.decrypt(crypto.encrypt("ABCDE1234F"), ""))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void valuesWrittenBeforeContextsExistedStillDecrypt() throws Exception {
        // The original format: AES-GCM with the key id alone as additional data (PAN, card numbers).
        byte[] iv = new byte[12];
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Base64.getDecoder().decode(TestCrypto.key("field t1")), "AES"),
                new GCMParameterSpec(128, iv));
        cipher.updateAAD("t1".getBytes(StandardCharsets.UTF_8));
        byte[] ct = cipher.doFinal("ABCDE1234F".getBytes(StandardCharsets.UTF_8));
        String legacy = "t1:" + Base64.getEncoder().encodeToString(ByteBuffer.allocate(12 + ct.length).put(iv).put(ct).array());

        assertThat(crypto.decrypt(legacy)).isEqualTo("ABCDE1234F");
        assertThat(crypto.decrypt(crypto.encrypt("ABCDE1234F"))).isEqualTo("ABCDE1234F");
    }

    @Test
    void aTamperedValueIsRefused() {
        String stored = crypto.encrypt("50100234567890", "payees.account_enc:pay_1");
        byte[] raw = Base64.getDecoder().decode(stored.substring(3));
        raw[raw.length - 1] ^= 1;
        String tampered = "t1:" + Base64.getEncoder().encodeToString(raw);

        assertThatThrownBy(() -> crypto.decrypt(tampered, "payees.account_enc:pay_1"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.decrypt("t1:AAAA", "payees.account_enc:pay_1"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void afterARotationOldValuesStillDecryptAndNewOnesUseTheNewKey() {
        String old = crypto.encrypt("50100234567890", "payees.account_enc:pay_1");
        CryptoService rotated = TestCrypto.create("t1:" + TestCrypto.key("field t1") + ",t2:" + TestCrypto.key("field t2"), "t2");

        assertThat(rotated.decrypt(old, "payees.account_enc:pay_1")).isEqualTo("50100234567890");
        assertThat(rotated.needsReencryption(old)).isTrue();
        String fresh = rotated.encrypt("50100234567890", "payees.account_enc:pay_1");
        assertThat(fresh).startsWith("t2:");
        assertThat(rotated.needsReencryption(fresh)).isFalse();
        // Relabelled to the old key id, it doesn't decrypt.
        assertThatThrownBy(() -> rotated.decrypt("t1" + fresh.substring(2), "payees.account_enc:pay_1"))
                .isInstanceOf(IllegalStateException.class);
    }
}
