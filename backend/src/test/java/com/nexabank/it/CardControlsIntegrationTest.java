package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.nexabank.audit.AuditActions;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

import tools.jackson.databind.JsonNode;

/**
 * Changing a card's settings from the Cards page. Anything that makes the card easier to use
 * (unfreezing it, switching a channel on, raising the daily limit) needs a fresh CARD_CONTROLS
 * MPIN token; making it safer (freezing, switching off, lowering the limit) does not, so a
 * customer who fears the card is lost never meets a PIN pad. A token is spent only by a change
 * that needed it and went through.
 *
 * <p>The demo credit card starts unfrozen, with online and contactless on, international and ATM
 * off, and a daily limit of 2,00,000 (up to 5,00,000 allowed). The flags are read back as
 * "frozen,online,international,contactless,atm,dailyLimit".
 */
class CardControlsIntegrationTest extends IntegrationTestBase {

    private static final String CREDIT = "NexaOne Metal";
    private static final String DEBIT = "Platinum Debit";
    private static final String SEEDED = "0,1,0,1,0,200000.00";
    private static final List<Map<String, Object>> LOOSENING = List.of(
            Map.of("frozen", false),
            Map.of("controls", Map.of("international", true)),
            Map.of("controls", Map.of("atm", true)),
            Map.of("dailyLimit", 300000));

    @Test
    void makingACardSaferNeedsNoMpin() {
        Session s = newCustomer();
        String card = cardId(s, CREDIT);
        assertThat(flags(card)).isEqualTo(SEEDED);

        Res frozen = patch(s, card, Map.of("frozen", true), null);
        assertThat(frozen.status()).as("%s", frozen).isEqualTo(200);
        assertThat(frozen.json().path("frozen").asBoolean()).isTrue();
        Res off = patch(s, card, Map.of("controls", Map.of("online", false, "contactless", false)), null);
        assertThat(off.status()).as("%s", off).isEqualTo(200);
        Res lower = patch(s, card, Map.of("dailyLimit", 50000), null);
        assertThat(lower.status()).as("%s", lower).isEqualTo(200);

        assertThat(flags(card)).isEqualTo("1,0,0,0,0,50000.00");
        assertThat(audits(s)).isEqualTo(3);
        assertThat(notifications(s, "Card ••4417 frozen")).isEqualTo(1);

        // Sending what the card already has changes nothing and asks for nothing.
        Res same = patch(s, card, Map.of("frozen", true, "dailyLimit", 50000), null);
        assertThat(same.status()).as("%s", same).isEqualTo(200);
        assertThat(audits(s)).isEqualTo(3);
    }

    @Test
    void makingACardEasierToUseNeedsAFreshCardControlsMpin() {
        Session s = newCustomer();
        String card = cardId(s, CREDIT);
        assertThat(patch(s, card, Map.of("frozen", true), null).status()).isEqualTo(200);
        String frozen = "1,1,0,1,0,200000.00";
        int audits = audits(s);

        for (Map<String, Object> change : LOOSENING) {
            Res none = patch(s, card, change, null);
            assertThat(none.status()).as("%s without a token: %s", change, none).isEqualTo(403);
            assertThat(none.code()).isEqualTo("STEP_UP_REQUIRED");
            assertThat(patch(s, card, change, "not-a-real-token").status()).as("%s forged", change).isEqualTo(403);
            Res payment = patch(s, card, change, stepUp(s, "PAYMENT"));
            assertThat(payment.status()).as("%s with a payment token: %s", change, payment).isEqualTo(403);
            assertThat(flags(card)).as("%s refused", change).isEqualTo(frozen);
        }
        assertThat(audits(s)).as("nothing changed").isEqualTo(audits);
        assertThat(notifications(s, "International use turned on")).isZero();

        for (Map<String, Object> change : LOOSENING) {
            Res ok = patch(s, card, change, stepUp(s, "CARD_CONTROLS"));
            assertThat(ok.status()).as("%s with a token: %s", change, ok).isEqualTo(200);
        }
        assertThat(flags(card)).isEqualTo("0,1,1,1,1,300000.00");
        assertThat(audits(s)).isEqualTo(audits + 4);
        assertThat(notifications(s, "International use turned on")).isEqualTo(1);
    }

    @Test
    void aChangeThatLoosensAnythingNeedsTheMpinAndOtherwiseChangesNothing() {
        Session s = newCustomer();
        String card = cardId(s, CREDIT);
        Map<String, Object> mixed = Map.of("frozen", true, "dailyLimit", 50000,
                "controls", Map.of("online", false, "international", true));

        Res none = patch(s, card, mixed, null);
        assertThat(none.status()).as("%s", none).isEqualTo(403);
        assertThat(flags(card)).as("not even the freeze").isEqualTo(SEEDED);
        assertThat(notifications(s, "Card ••4417 frozen")).isZero();

        Res ok = patch(s, card, mixed, stepUp(s, "CARD_CONTROLS"));
        assertThat(ok.status()).as("%s", ok).isEqualTo(200);
        assertThat(flags(card)).isEqualTo("1,0,1,1,0,50000.00");
    }

    @Test
    void aTokenIsSpentOnlyByAChangeThatNeededItAndWentThrough() {
        Session s = newCustomer();
        String card = cardId(s, CREDIT);
        String token = stepUp(s, "CARD_CONTROLS");

        // Safer changes and no-ops leave it unspent.
        assertThat(patch(s, card, Map.of("frozen", true), token).status()).isEqualTo(200);
        assertThat(patch(s, card, Map.of("frozen", true), token).status()).isEqualTo(200);
        // So do changes refused for what they ask.
        Res odd = patch(s, card, Map.of("frozen", false, "dailyLimit", 12345), token);
        assertThat(odd.status()).as("%s", odd).isEqualTo(400);
        assertThat(odd.json().path("fields").has("dailyLimit")).as("%s", odd).isTrue();
        Res high = patch(s, card, Map.of("dailyLimit", 600000), token);
        assertThat(high.status()).as("%s", high).isEqualTo(400);
        assertThat(flags(card)).isEqualTo("1,1,0,1,0,200000.00");

        Res unfrozen = patch(s, card, Map.of("frozen", false), token);
        assertThat(unfrozen.status()).as("still good: %s", unfrozen).isEqualTo(200);
        Res again = patch(s, card, Map.of("controls", Map.of("international", true)), token);
        assertThat(again.status()).as("used once: %s", again).isEqualTo(403);
        assertThat(again.code()).isEqualTo("STEP_UP_REQUIRED");
        assertThat(flags(card)).isEqualTo(SEEDED);
    }

    @Test
    void aBlockedOrSomeoneElsesCardIsRefusedBeforeTheTokenIsSpent() {
        Session s = newCustomer();
        Session other = newCustomer();
        String credit = cardId(s, CREDIT);
        String theirs = cardId(other, CREDIT);
        String token = stepUp(s, "CARD_CONTROLS");

        Res notFound = patch(s, theirs, Map.of("controls", Map.of("international", true)), token);
        assertThat(notFound.status()).as("%s", notFound).isEqualTo(404);
        assertThat(flags(theirs)).isEqualTo(SEEDED);

        Res blocked = api.post("/cards/" + credit + "/block").as(s).stepUp(stepUp(s, "CARD_BLOCK"))
                .json(Map.of("reason", "Lost")).send();
        assertThat(blocked.status()).as("%s", blocked).isEqualTo(200);
        Res onBlocked = patch(s, credit, Map.of("controls", Map.of("international", true)), token);
        assertThat(onBlocked.status()).as("%s", onBlocked).isEqualTo(422);
        assertThat(onBlocked.code()).isEqualTo("CARD_BLOCKED");

        // The same token still opens the debit card abroad.
        String debit = cardId(s, DEBIT);
        Res abroad = patch(s, debit, Map.of("controls", Map.of("international", true)), token);
        assertThat(abroad.status()).as("%s", abroad).isEqualTo(200);
        assertThat(abroad.json().path("controls").path("international").asBoolean()).isTrue();
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private Res patch(Session s, String cardId, Map<String, Object> body, String stepUpToken) {
        Api.Request r = api.patch("/cards/" + cardId).as(s).json(body);
        if (stepUpToken != null) {
            r.stepUp(stepUpToken);
        }
        return r.send();
    }

    private String cardId(Session s, String name) {
        for (JsonNode c : snapshot(s).path("cards").values()) {
            if (name.equals(c.path("name").asString())) {
                return c.path("id").asString();
            }
        }
        throw new AssertionError("no " + name + " card for " + s);
    }

    private String flags(String cardId) {
        return jdbc.sql("""
                SELECT CONCAT_WS(',', frozen + 0, ctl_online + 0, ctl_international + 0, ctl_contactless + 0,
                                 ctl_atm + 0, daily_limit)
                FROM cards WHERE id = :id
                """).param("id", cardId).query(String.class).single();
    }

    private int audits(Session s) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE subject_user_id = :u AND action = :a AND outcome = 'SUCCESS'")
                .param("u", s.userId()).param("a", AuditActions.CARD_UPDATE).query(Integer.class).single();
    }

    private int notifications(Session s, String title) {
        return jdbc.sql("SELECT COUNT(*) FROM notifications WHERE user_id = :u AND title = :t")
                .param("u", s.userId()).param("t", title).query(Integer.class).single();
    }
}
