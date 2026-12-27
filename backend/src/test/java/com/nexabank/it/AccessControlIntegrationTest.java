package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.nexabank.auth.Role;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

import tools.jackson.databind.JsonNode;

/**
 * Who may touch what. Customer A, with valid tokens and step-ups of their own, aims every route
 * that takes an object id at customer B's objects, and B's data must not change. Then the role
 * walls between customers and staff, and what the actuator exposes.
 */
class AccessControlIntegrationTest extends IntegrationTestBase {

    @Test
    void aCustomerCannotReachAnotherCustomersObjects() {
        Session a = newCustomer();
        Session b = newCustomer();
        Mine mine = Mine.of(snapshot(a), primaryAccount(a));
        Mine theirs = Mine.of(snapshot(b), primaryAccount(b));
        JsonNode before = snapshot(b);
        BigDecimal theirBalance = balance(theirs.account);

        List<String> failures = new ArrayList<>();
        // Object ids in the path.
        expectNotFound(failures, "add money to B's account", api.post("/accounts/" + theirs.account + "/add-money")
                .as(a).idempotencyKey(idempotencyKey()).json(Map.of("amount", 100, "source", "UPI")));
        expectNotFound(failures, "edit B's payee", api.put("/payees/" + theirs.payee).as(a)
                .json(Map.of("nickname", "Mine now", "favourite", true)));
        expectNotFound(failures, "freeze B's card", api.patch("/cards/" + theirs.card).as(a)
                .json(Map.of("frozen", true)));
        expectNotFound(failures, "reveal B's card", api.post("/cards/" + theirs.card + "/reveal").as(a)
                .stepUp(stepUp(a, "CARD_REVEAL")));
        expectNotFound(failures, "block B's card", api.post("/cards/" + theirs.card + "/block").as(a)
                .stepUp(stepUp(a, "CARD_BLOCK")).json(Map.of("reason", "Lost")));
        expectNotFound(failures, "replace B's card", api.post("/cards/" + theirs.card + "/replace").as(a));
        expectNotFound(failures, "pay B's credit card", api.post("/cards/" + theirs.creditCard + "/pay").as(a)
                .stepUp(stepUp(a, "PAYMENT")).idempotencyKey(idempotencyKey())
                .json(Map.of("amount", 100, "fromAccountId", mine.account)));
        expectNotFound(failures, "redeem B's points", api.post("/cards/" + theirs.creditCard + "/redeem").as(a)
                .idempotencyKey(idempotencyKey()));
        expectNotFound(failures, "edit B's biller", api.put("/billers/" + theirs.biller).as(a)
                .json(Map.of("nickname", "Mine now", "autopay", true)));
        expectNotFound(failures, "pay B's bill", api.post("/bills/" + theirs.biller + "/pay").as(a)
                .stepUp(stepUp(a, "PAYMENT")).idempotencyKey(idempotencyKey())
                .json(Map.of("amount", 100, "fromAccountId", mine.account)));
        expectNotFound(failures, "edit B's goal", api.put("/goals/" + theirs.goal).as(a)
                .json(Map.of("name", "Mine now", "target", 50000)));
        expectNotFound(failures, "fund B's goal", api.post("/goals/" + theirs.goal + "/fund").as(a)
                .idempotencyKey(idempotencyKey()).json(Map.of("amount", 100, "fromAccountId", mine.account)));
        expectNotFound(failures, "close B's goal", api.delete("/goals/" + theirs.goal + "?refundTo=" + mine.account)
                .as(a).idempotencyKey(idempotencyKey()));
        expectNotFound(failures, "end B's session", api.delete("/me/sessions/" + AuthIntegrationTest.sessionIdOf(b))
                .as(a));
        // Another customer's ids in the body, with A's own objects in the path.
        expectNotFound(failures, "transfer from B's account", api.post("/transfers").as(a)
                .stepUp(stepUp(a, "PAYMENT")).idempotencyKey(idempotencyKey()).json(Map.of("fromAccountId",
                        theirs.account, "amount", 100, "mode", "IMPS", "payeeId", mine.payee)));
        expectNotFound(failures, "transfer to B's payee", api.post("/transfers").as(a)
                .stepUp(stepUp(a, "PAYMENT")).idempotencyKey(idempotencyKey()).json(Map.of("fromAccountId",
                        mine.account, "amount", 100, "mode", "IMPS", "payeeId", theirs.payee)));
        expectNotFound(failures, "pay my card from B's account", api.post("/cards/" + mine.creditCard + "/pay")
                .as(a).stepUp(stepUp(a, "PAYMENT")).idempotencyKey(idempotencyKey())
                .json(Map.of("amount", 100, "fromAccountId", theirs.account)));
        expectNotFound(failures, "pay my bill from B's account", api.post("/bills/" + mine.biller + "/pay").as(a)
                .stepUp(stepUp(a, "PAYMENT")).idempotencyKey(idempotencyKey())
                .json(Map.of("amount", mine.billDue, "fromAccountId", theirs.account)));
        expectNotFound(failures, "fund my goal from B's account", api.post("/goals/" + mine.goal + "/fund").as(a)
                .idempotencyKey(idempotencyKey()).json(Map.of("amount", 100, "fromAccountId", theirs.account)));
        expectNotFound(failures, "open a deposit from B's account", api.post("/deposits").as(a)
                .idempotencyKey(idempotencyKey()).json(Map.of("amount", 10000, "months", 12,
                        "fromAccountId", theirs.account)));

        assertThat(failures).as("routes that did not answer 404 NOT_FOUND").isEmpty();
        assertThat(balance(theirs.account)).isEqualByComparingTo(theirBalance);
        JsonNode after = snapshot(b);
        for (String part : List.of("accounts", "cards", "payees", "billers", "goals", "transactions")) {
            assertThat(after.path(part)).as("B's %s", part).isEqualTo(before.path(part));
        }
        assertThat(api.get("/me/sessions").as(b).send().status()).as("B is still signed in").isEqualTo(200);
    }

    @Test
    void anotherCustomersIdLooksTheSameAsAnIdThatDoesNotExist() {
        Session a = newCustomer();
        Session b = newCustomer();
        String theirCard = snapshot(b).path("cards").get(0).path("id").asString();
        Res theirs = api.patch("/cards/" + theirCard).as(a).json(Map.of("frozen", true)).send();
        Res nobody = api.patch("/cards/crd_00000000000000000000").as(a).json(Map.of("frozen", true)).send();
        assertThat(theirs.status()).isEqualTo(nobody.status()).isEqualTo(404);
        assertThat(theirs.code()).isEqualTo(nobody.code());
        assertThat(theirs.field("message")).isEqualTo(nobody.field("message"));
    }

    @Test
    void listsShowOnlyTheCallersOwnRows() {
        Session a = newCustomer();
        Session b = newCustomer();
        JsonNode theirs = snapshot(b);
        String everythingA = api.get("/me/snapshot").as(a).send().text() + api.get("/accounts").as(a).send().text()
                + api.get("/payees").as(a).send().text() + api.get("/notifications").as(a).send().text()
                + api.get("/me/sessions").as(a).send().text();
        for (String part : List.of("accounts", "cards", "payees", "billers", "goals")) {
            for (JsonNode row : theirs.path(part).values()) {
                assertThat(everythingA).as("B's %s %s in A's responses", part, row.path("id"))
                        .doesNotContain(row.path("id").asString());
            }
        }
        assertThat(everythingA).doesNotContain(b.userId()).doesNotContain(b.email());
    }

    @Test
    void customersCannotUseTheStaffApi() {
        Session customer = newCustomer();
        for (String path : List.of("/admin/users?q=example", "/admin/users/" + customer.userId(), "/admin/audit")) {
            Res r = api.get(path).as(customer).send();
            assertThat(r.status()).as("GET %s: %s", path, r).isEqualTo(403);
        }
        Res lock = api.post("/admin/users/" + customer.userId() + "/lock").as(customer)
                .json(Map.of("reason", "self", "password", PASSWORD)).send();
        assertThat(lock.status()).isEqualTo(403);
    }

    @Test
    void staffCannotUseTheCustomerApi() {
        for (Role role : List.of(Role.SUPPORT, Role.ADMIN)) {
            Session staff = newStaff(role);
            assertThat(api.get("/me").as(staff).send().status()).as("%s GET /me", role).isEqualTo(200);
            for (String path : List.of("/accounts", "/me/snapshot", "/payees", "/notifications", "/me/profile")) {
                Res r = api.get(path).as(staff).send();
                assertThat(r.status()).as("%s GET %s: %s", role, path, r).isEqualTo(403);
            }
            Res pay = api.post("/transfers").as(staff).idempotencyKey(idempotencyKey()).json(Map.of(
                    "fromAccountId", "acc_00000000000000000000", "amount", 1, "mode", "IMPS", "payeeId", "x")).send();
            assertThat(pay.status()).as("%s transfer: %s", role, pay).isEqualTo(403);
            Res mpin = api.post("/me/mpin/verify").as(staff).json(Map.of("mpin", MPIN, "purpose", "PAYMENT")).send();
            assertThat(mpin.status()).as("%s step-up", role).isEqualTo(403);
        }
    }

    @Test
    void rolesAreReadFromTheDatabaseOnEveryRequest() {
        Session s = newCustomer();
        assertThat(api.get("/accounts").as(s).send().status()).isEqualTo(200);
        jdbc.sql("DELETE FROM user_roles WHERE user_id = :id").param("id", s.userId()).update();
        jdbc.sql("INSERT INTO user_roles (user_id, role) VALUES (:id, 'SUPPORT')").param("id", s.userId()).update();
        assertThat(api.get("/accounts").as(s).send().status()).as("the same token after losing CUSTOMER")
                .isEqualTo(403);
        Res me = api.get("/me").as(s).send();
        assertThat(me.json().path("roles").values()).extracting(JsonNode::asString).containsExactly("SUPPORT");
    }

    @Test
    void withoutATokenEverythingButSignInIs401() {
        for (String path : List.of("/me", "/accounts", "/me/snapshot", "/admin/users?q=example", "/admin/audit",
                "/me/sessions")) {
            Res r = api.get(path).send();
            assertThat(r.status()).as("GET %s: %s", path, r).isEqualTo(401);
            assertThat(r.header("WWW-Authenticate")).as("GET %s", path).isPresent();
        }
        Res pay = api.post("/transfers").idempotencyKey(idempotencyKey()).json(Map.of("amount", 1)).send();
        assertThat(pay.status()).isEqualTo(401);
    }

    @Test
    void theActuatorShowsHealthAndNothingElse() {
        Res health = api.get("/actuator/health").send();
        assertThat(health.status()).isEqualTo(200);
        assertThat(health.json().path("status").asString()).isEqualTo("UP");
        assertThat(health.text()).doesNotContainIgnoringCase("mysql").doesNotContainIgnoringCase("jdbc");
        Session admin = signIn(ADMIN_EMAIL, ADMIN_PASSWORD);
        for (String path : List.of("/actuator", "/actuator/env", "/actuator/beans", "/actuator/configprops",
                "/actuator/heapdump", "/actuator/threaddump", "/actuator/loggers", "/actuator/mappings",
                "/actuator/metrics", "/actuator/info", "/actuator/health/db")) {
            Res anon = api.get(path).send();
            Res staff = api.get(path).as(admin).send();
            assertThat(anon.status()).as("GET %s anonymous: %s", path, anon).isNotEqualTo(200);
            assertThat(staff.status()).as("GET %s as admin: %s", path, staff).isNotEqualTo(200);
        }
    }

    @Test
    void unmappedPathsAreDeniedNotServed() {
        Session s = newCustomer();
        for (String path : List.of("/api/v2/accounts", "/api/accounts", "/internal/users", "/index.html",
                "/api/v1/../actuator/env")) {
            Res r = api.get(path).as(s).send();
            assertThat(r.status()).as("GET %s: %s", path, r).isIn(400, 401, 403, 404);
        }
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private static void expectNotFound(List<String> failures, String what, Api.Request request) {
        Res r = request.send();
        if (r.status() != 404 || !"NOT_FOUND".equals(r.code())) {
            failures.add(what + " -> " + r);
        }
    }

    /** One customer's object ids, from the demo dataset every new customer gets. */
    private record Mine(String account, String payee, String card, String creditCard, String biller,
            BigDecimal billDue, String goal) {

        static Mine of(JsonNode snapshot, JsonNode primary) {
            String credit = null;
            for (JsonNode c : snapshot.path("cards").values()) {
                if ("credit".equals(c.path("kind").asString())) {
                    credit = c.path("id").asString();
                }
            }
            // A biller with a bill due, so a payment of exactly that passes the amount rule and
            // only the account can stop it.
            String biller = null;
            BigDecimal due = null;
            for (JsonNode b : snapshot.path("billers").values()) {
                if (b.path("amountDue").isNumber() && b.path("amountDue").decimalValue().signum() > 0) {
                    biller = b.path("id").asString();
                    due = b.path("amountDue").decimalValue();
                    break;
                }
            }
            Mine m = new Mine(primary.path("id").asString(), first(snapshot, "payees"), first(snapshot, "cards"),
                    credit, biller, due, first(snapshot, "goals"));
            assertThat(List.of(m.account, m.payee, m.card, m.goal)).doesNotContainNull();
            assertThat(m.creditCard).as("a credit card in the demo dataset").isNotNull();
            assertThat(m.biller).as("a biller with a bill due in the demo dataset").isNotNull();
            return m;
        }

        private static String first(JsonNode snapshot, String part) {
            JsonNode rows = snapshot.path(part);
            assertThat(rows.size()).as("%s in the demo dataset", part).isPositive();
            return rows.get(0).path("id").asString();
        }
    }
}
