package com.nexabank.cards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nexabank.cards.CardRules.Controls;
import com.nexabank.common.Ids;
import com.nexabank.security.CryptoService;
import com.nexabank.security.TestCrypto;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Random;
import org.junit.jupiter.api.Test;

class CardPansTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private final CryptoService crypto = TestCrypto.create();
    private final CardPans pans = new CardPans(crypto);
    private final String pan = CardNumbers.newPan("visa", new Random(5));

    @Test
    void aNumberIsSealedForItsCard() {
        String id = Ids.newId(Ids.CARD);

        CardPans.Sealed sealed = pans.seal(id, pan);

        assertThat(sealed.last4()).isEqualTo(pan.substring(pan.length() - 4));
        assertThat(sealed.encrypted()).startsWith("t1:").doesNotContain(pan);
        // The context format is part of the stored data: changing it would strand every card.
        assertThat(crypto.decrypt(sealed.encrypted(), "cards.pan_enc:" + id)).isEqualTo(pan);
        assertThat(pans.reveal(card(id, sealed))).isEqualTo(pan);
    }

    @Test
    void aNumberSealedForOneCardDoesNotOpenOnAnother() {
        CardPans.Sealed sealed = pans.seal(Ids.newId(Ids.CARD), pan);
        Card other = card(Ids.newId(Ids.CARD), sealed);

        assertThatThrownBy(() -> pans.reveal(other)).isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(pan);
    }

    @Test
    void aCardNeedsACardId() {
        CardPans.Sealed sealed = pans.seal("usr_x", pan);

        assertThatThrownBy(() -> card("usr_x", sealed)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> card(null, sealed)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pans.seal(null, pan)).isInstanceOf(NullPointerException.class);
    }

    private static Card card(String id, CardPans.Sealed number) {
        return new Card(id, "usr_a", "debit", "NexaOne Debit", "visa", number, "AARAV SHARMA", "08/30", "mint",
                BigDecimal.ZERO, new BigDecimal("100000"), new Controls(true, false, true, true), null, NOW);
    }
}
