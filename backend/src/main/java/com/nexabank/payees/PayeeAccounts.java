package com.nexabank.payees;

import java.util.Objects;

import org.springframework.stereotype.Component;

import com.nexabank.common.Masking;
import com.nexabank.security.CryptoService;

/**
 * How a payee's account number is stored. The number itself is never kept in plain text:
 *
 * <ul>
 *   <li>{@code account_enc}: AES-256-GCM under the field keyring, bound to the payee's id, so
 *       the ciphertext can't be moved to another payee row.
 *   <li>{@code account_hash}: an HMAC of the owner's id and the number, for the "already saved"
 *       check. Keyed and per customer, so it can't be reversed by trying every number, and two
 *       customers who pay the same account get different hashes.
 *   <li>{@code account_masked}: what the app shows ("XXXXXXXXXX7734").
 * </ul>
 *
 * Nothing in the API needs the full number back, so it is decrypted only by {@link #reveal},
 * which exists for a payment-rail integration and for tests.
 */
@Component
public class PayeeAccounts {

    private static final String HASH_DOMAIN = "payee-account";

    private final CryptoService crypto;

    public PayeeAccounts(CryptoService crypto) {
        this.crypto = crypto;
    }

    /** The stored form of a validated account number. */
    public record Sealed(String encrypted, String hash, String masked) {
        public Sealed {
            Objects.requireNonNull(encrypted);
            Objects.requireNonNull(hash);
            Objects.requireNonNull(masked);
        }
    }

    public Sealed seal(String payeeId, String userId, String accountNumber) {
        return new Sealed(crypto.encrypt(accountNumber, context(payeeId)), hash(userId, accountNumber),
                Masking.accountNumber(accountNumber));
    }

    /** The duplicate-check hash of {@code accountNumber} among {@code userId}'s payees. */
    public String hash(String userId, String accountNumber) {
        return crypto.hmacHex(HASH_DOMAIN, userId + ":" + accountNumber);
    }

    /** The full account number. Not used by any endpoint; see the class comment. */
    public String reveal(Payee payee) {
        return crypto.decrypt(payee.getAccountEncrypted(), context(payee.getId()));
    }

    static String context(String payeeId) {
        return "payees.account_enc:" + Objects.requireNonNull(payeeId);
    }
}
