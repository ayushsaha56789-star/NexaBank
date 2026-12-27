package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.nexabank.cards.CardPans;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;
import com.nexabank.profile.CustomerProfile;
import com.nexabank.security.CryptoService;

/**
 * How the running API stores card numbers and PANs: each bound to its own row, so a value copied
 * onto another customer's row is refused instead of shown to them.
 */
class CardNumberStorageIntegrationTest extends IntegrationTestBase {

    @Autowired
    private CryptoService crypto;

    @Test
    void theSchemaIsAtVersion6() {
        assertThat(jdbc.sql("SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL")
                .query(String.class).list()).contains("6");
    }

    @Test
    void cardNumbersAndPansAreStoredBoundToTheirRow() {
        Session s = newCustomer();
        String card = firstCard(s);
        String stored = storedCard(card);

        assertThat(stored).startsWith("v1:");
        String number = reveal(s, card);
        assertThat(stored).doesNotContain(number);
        assertThat(crypto.decrypt(stored, CardPans.context(card))).isEqualTo(number);
        assertThatThrownBy(() -> crypto.decryptUnbound(stored)).isInstanceOf(IllegalStateException.class);

        String pan = storedPan(s);
        assertThat(pan).startsWith("v1:");
        String plain = crypto.decrypt(pan, CustomerProfile.panContext(s.userId()));
        assertThat(plain).hasSize(10);
        assertThat(pan).doesNotContain(plain);
        assertThatThrownBy(() -> crypto.decryptUnbound(pan)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aCardNumberCopiedOntoAnotherCustomersCardIsRefused() {
        Session a = newCustomer();
        Session b = newCustomer();
        String aCard = firstCard(a);
        String bCard = firstCard(b);
        String aStored = storedCard(aCard);
        String bNumber = reveal(b, bCard);

        // Someone with write access to the database puts B's number on A's card.
        setStoredCard(aCard, storedCard(bCard));
        Res swapped = api.post("/cards/" + aCard + "/reveal").as(a).stepUp(stepUp(a, "CARD_REVEAL")).send();
        assertThat(swapped.status()).isEqualTo(500);
        assertThat(swapped.text().replace(" ", "")).doesNotContain(bNumber).doesNotContain(aCard);

        setStoredCard(aCard, aStored);
        assertThat(reveal(a, aCard)).isNotEqualTo(bNumber);
    }

    @Test
    void aPanCopiedOntoAnotherCustomersProfileIsRefused() {
        Session a = newCustomer();
        Session b = newCustomer();
        String aPan = storedPan(a);

        setStoredPan(a, storedPan(b));
        assertThat(api.get("/me/profile").as(a).send().status()).isEqualTo(500);

        setStoredPan(a, aPan);
        Res restored = api.get("/me/profile").as(a).send();
        assertThat(restored.status()).isEqualTo(200);
        assertThat(restored.field("pan")).matches("[A-Z]{3}XXXX[0-9A-Z]{3}");
    }

    @Test
    void aReplacementNumberIsBoundToTheSameCard() {
        Session s = newCustomer();
        String card = firstCard(s);
        String before = storedCard(card);
        Res blocked = api.post("/cards/" + card + "/block").as(s).stepUp(stepUp(s, "CARD_BLOCK"))
                .json(Map.of("reason", "Lost")).send();
        assertThat(blocked.status()).as("block: %s", blocked).isEqualTo(200);

        Res replaced = api.post("/cards/" + card + "/replace").as(s).send();
        assertThat(replaced.status()).as("replace: %s", replaced).isEqualTo(200);

        String after = storedCard(card);
        assertThat(after).isNotEqualTo(before).startsWith("v1:");
        String number = reveal(s, card);
        assertThat(number).endsWith(replaced.field("last4"));
        assertThat(crypto.decrypt(after, CardPans.context(card))).isEqualTo(number);
    }

    private String firstCard(Session s) {
        return snapshot(s).path("cards").get(0).path("id").asString();
    }

    private String reveal(Session s, String card) {
        Res r = api.post("/cards/" + card + "/reveal").as(s).stepUp(stepUp(s, "CARD_REVEAL")).send();
        assertThat(r.status()).as("reveal: %s", r).isEqualTo(200);
        return r.field("number").replace(" ", "");
    }

    private String storedCard(String card) {
        return jdbc.sql("SELECT pan_enc FROM cards WHERE id = :id").param("id", card).query(String.class).single();
    }

    private void setStoredCard(String card, String value) {
        assertThat(jdbc.sql("UPDATE cards SET pan_enc = :v WHERE id = :id").param("v", value).param("id", card)
                .update()).isEqualTo(1);
    }

    private String storedPan(Session s) {
        return jdbc.sql("SELECT pan_enc FROM customer_profiles WHERE user_id = :u").param("u", s.userId())
                .query(String.class).single();
    }

    private void setStoredPan(Session s, String value) {
        assertThat(jdbc.sql("UPDATE customer_profiles SET pan_enc = :v WHERE user_id = :u").param("v", value)
                .param("u", s.userId()).update()).isEqualTo(1);
    }
}
