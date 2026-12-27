package com.nexabank.cards;

import com.nexabank.security.CryptoService;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * How a card's full number is stored: AES-256-GCM under the field keyring, bound to the card's
 * id ({@code cards.pan_enc}), so the ciphertext can't be moved onto another customer's card.
 * Loading a card doesn't decrypt it; only {@link #reveal} does, for the reveal endpoint and the
 * CVV.
 */
@Component
public class CardPans {

    private final CryptoService crypto;

    public CardPans(CryptoService crypto) {
        this.crypto = crypto;
    }

    /** The stored form of a card number, and the last four digits the app shows. */
    public record Sealed(String encrypted, String last4) {
        public Sealed {
            Objects.requireNonNull(encrypted, "encrypted");
            Objects.requireNonNull(last4, "last4");
        }
    }

    /** {@code pan} sealed for the card {@code cardId}. */
    public Sealed seal(String cardId, String pan) {
        Objects.requireNonNull(pan, "pan");
        return new Sealed(crypto.encrypt(pan, context(cardId)), CardNumbers.last4(pan));
    }

    /** The card's full number. */
    public String reveal(Card card) {
        return crypto.decrypt(card.getPanEncrypted(), context(card.getId()));
    }

    /** The associated data that binds a card number to its card. */
    public static String context(String cardId) {
        return "cards.pan_enc:" + Objects.requireNonNull(cardId, "cardId");
    }
}
