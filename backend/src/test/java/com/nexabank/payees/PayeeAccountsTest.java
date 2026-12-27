package com.nexabank.payees;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.nexabank.security.TestCrypto;

class PayeeAccountsTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private final PayeeAccounts accounts = new PayeeAccounts(TestCrypto.create());

    @Test
    void sealsANumberSoOnlyTheMaskShowsIt() {
        PayeeAccounts.Sealed s = accounts.seal("pay_1", "usr_1", "50100234567890");

        assertThat(s.masked()).isEqualTo("XXXXXXXXXX7890");
        assertThat(s.encrypted()).startsWith("t1:").doesNotContain("50100234567890");
        assertThat(s.hash()).matches("[0-9a-f]{64}").doesNotContain("50100234567890");
        assertThat(accounts.reveal(payee("pay_1", "usr_1", s))).isEqualTo("50100234567890");
    }

    @Test
    void theDuplicateHashIsPerCustomer() {
        String hash = accounts.hash("usr_1", "50100234567890");

        assertThat(accounts.seal("pay_9", "usr_1", "50100234567890").hash()).isEqualTo(hash);
        assertThat(accounts.hash("usr_2", "50100234567890")).isNotEqualTo(hash);
        assertThat(accounts.hash("usr_1", "50100234567891")).isNotEqualTo(hash);
        // userId and number are joined with ':', which neither contains.
        assertThat(accounts.hash("usr_1", "1234567890")).isNotEqualTo(accounts.hash("usr_11", "234567890"));
    }

    @Test
    void anEncryptedNumberCopiedToAnotherPayeeDoesNotDecrypt() {
        PayeeAccounts.Sealed victim = accounts.seal("pay_1", "usr_1", "50100234567890");
        PayeeAccounts.Sealed copied = new PayeeAccounts.Sealed(victim.encrypted(), victim.hash(), victim.masked());

        assertThatThrownBy(() -> accounts.reveal(payee("pay_2", "usr_2", copied)))
                .isInstanceOf(IllegalStateException.class);
    }

    private static Payee payee(String id, String userId, PayeeAccounts.Sealed account) {
        return new Payee(id, userId, "Farah Khan", null, "Union Bank", account, "UBIN0531234", null, false, null, NOW);
    }
}
