package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.nexabank.auth.Role;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;

import tools.jackson.databind.JsonNode;

/**
 * The staff API: what SUPPORT and ADMIN may see and do, what they never see (balances, secrets,
 * unmasked contact details), and that every staff action lands in the audit log.
 */
class AdminIntegrationTest extends IntegrationTestBase {

    @Test
    void theBootstrappedAdminSignsInWithPasswordAndOtp() {
        Session admin = signIn(ADMIN_EMAIL, ADMIN_PASSWORD);
        Res me = api.get("/me").as(admin).send();
        assertThat(me.status()).isEqualTo(200);
        assertThat(roles(me.json())).containsExactly("ADMIN");
    }

    /**
     * Even where customers' codes come back as devOtp (development, the sandbox), a staff code
     * goes only to the staff member's mailbox: a sandbox must not hand out staff sign-ins.
     */
    @Test
    void aStaffCodeIsNeverInTheResponse() {
        Res login = api.post("/auth/login").json(Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD)).send();
        assertThat(login.status()).as("%s", login).isEqualTo(200);
        assertThat(login.field("devOtp")).isNull();
        assertThat(inbox.lastCodeFor(ADMIN_EMAIL)).isPresent();

        clock.advance(java.time.Duration.ofMinutes(1));
        Res resent = api.post("/auth/otp/resend").json(Map.of("challengeId", login.field("challengeId"))).send();
        assertThat(resent.status()).as("%s", resent).isEqualTo(200);
        assertThat(resent.field("devOtp")).as("nor on a resend").isNull();

        Session c = newCustomer();
        Res customer = api.post("/auth/login").json(Map.of("email", c.email(), "password", PASSWORD)).send();
        assertThat(customer.field("devOtp")).as("a customer's code still is, here").isNotBlank();
    }

    @Test
    void searchFindsCustomersAndShowsThemMasked() {
        Session admin = newStaff(Role.ADMIN);
        Session c = newCustomer();

        Res byId = api.get("/admin/users?q=" + c.userId()).as(admin).send();
        assertThat(byId.status()).as("%s", byId).isEqualTo(200);
        assertThat(ids(byId.json())).containsExactly(c.userId());
        assertThat(byId.header("Cache-Control").orElse("")).contains("no-store");

        Res byEmail = api.get("/admin/users?q=" + c.email()).as(admin).send();
        assertThat(ids(byEmail.json())).containsExactly(c.userId());
        JsonNode row = byEmail.json().get(0);
        assertThat(row.path("email").asString()).contains("•").isNotEqualTo(c.email());
        assertThat(row.path("phone").asString()).contains("•");
        assertThat(byEmail.text()).doesNotContain(c.email()).doesNotContainIgnoringCase("balance");
    }

    @Test
    void searchTermsAreBoundedAndWildcardsAreLiteral() {
        Session admin = newStaff(Role.ADMIN);
        newCustomer();
        for (String q : List.of("ab", "x".repeat(101), "")) {
            assertThat(api.get("/admin/users?q=" + q).as(admin).send().status()).as("q=%s", q).isEqualTo(400);
        }
        assertThat(api.get("/admin/users?q=example&limit=0").as(admin).send().status()).isEqualTo(400);
        assertThat(api.get("/admin/users?q=example&limit=51").as(admin).send().status()).isEqualTo(400);
        Res percent = api.get("/admin/users?q=%25%25%25").as(admin).send();
        assertThat(percent.status()).isEqualTo(200);
        assertThat(percent.json().size()).as("%%%% matches only a literal %%%%").isZero();
        Res underscore = api.get("/admin/users?q=e_a").as(admin).send();
        assertThat(underscore.json().size()).as("_ matches only a literal _: %s", underscore).isZero();
    }

    @Test
    void emailAndPhoneMatchOnlyWholeWhileNamesMatchInPart() {
        Session admin = newStaff(Role.ADMIN);
        Session c = newCustomer();
        Map<String, Object> u = jdbc.sql("SELECT phone, first_name, last_name FROM users WHERE id = :id")
                .param("id", c.userId()).query().singleRow();
        String phone = (String) u.get("phone"); // "+91 98765 43210"
        String digits = phone.substring(4).replace(" ", "");
        String local = c.email().substring(0, c.email().indexOf('@'));

        for (String whole : List.of(c.email(), "  " + c.email().toUpperCase() + " ", phone, digits, "0" + digits,
                "+91-" + digits, u.get("first_name") + " " + u.get("last_name"))) {
            assertThat(find(admin, whole)).as("q=%s", whole).contains(c.userId());
        }
        for (String part : List.of(local, c.email().substring(1), c.email().substring(c.email().indexOf('@')),
                digits.substring(0, 7), digits.substring(3), phone.substring(0, 9))) {
            assertThat(find(admin, part)).as("a fragment of an email or phone finds nobody: q=%s", part)
                    .doesNotContain(c.userId());
        }

        // The audit says what kind of search it was, never the term.
        List<String> details = jdbc.sql("SELECT details FROM audit_log WHERE actor_user_id = :a"
                + " AND action = 'ADMIN_USER_VIEW' ORDER BY id").param("a", admin.userId()).query(String.class).list();
        assertThat(details).contains("search by email, 1 results", "search by phone, 1 results")
                .noneMatch(d -> d.contains(digits.substring(5)) || d.contains(local));
    }

    @Test
    void theDetailShowsMaskedDataNoBalancesAndNoSecrets() {
        Session admin = newStaff(Role.ADMIN);
        Session c = newCustomer();
        Res r = api.get("/admin/users/" + c.userId()).as(admin).send();
        assertThat(r.status()).as("%s", r).isEqualTo(200);
        JsonNode d = r.json();
        assertThat(d.path("email").asString()).contains("•");
        assertThat(d.path("phone").asString()).contains("•");
        assertThat(d.path("mpinSet").asBoolean()).isTrue();
        assertThat(d.path("customerId").asString()).startsWith("NX");
        assertThat(d.path("accounts").size()).isPositive();
        for (JsonNode a : d.path("accounts").values()) {
            assertThat(a.path("number").asString()).as("account number").startsWith("X");
        }
        assertThat(d.path("sessions").size()).isPositive();
        assertThat(d.path("sessions").get(0).path("ip").asString()).as("admins see session IPs").isNotBlank();
        String raw = r.text();
        assertThat(raw).doesNotContainIgnoringCase("balance").doesNotContainIgnoringCase("maturity")
                .doesNotContain("passwordHash").doesNotContain("mpinHash").doesNotContain("argon2")
                .doesNotContain("\"pan\"").doesNotContain(c.email());
        for (String bad : List.of("usr_00000000000000000000", "nope", "..%2F..%2Fetc")) {
            assertThat(api.get("/admin/users/" + bad).as(admin).send().status()).as(bad).isIn(400, 404);
        }
    }

    @Test
    void lockingNeedsAReasonAndTheStaffPasswordAndEndsTheCustomersSessions() {
        Session admin = newStaff(Role.ADMIN);
        Session c = newCustomer();
        String lock = "/admin/users/" + c.userId() + "/lock";

        assertThat(api.post(lock).as(admin).json(Map.of("reason", "fraud check")).send().status())
                .as("no password").isEqualTo(400);
        assertThat(api.post(lock).as(admin).json(Map.of("password", ADMIN_PASSWORD)).send().status())
                .as("no reason").isEqualTo(400);
        assertThat(api.post(lock).as(admin).json(Map.of("reason", "x".repeat(201), "password", ADMIN_PASSWORD))
                .send().status()).as("reason too long").isEqualTo(400);
        Res wrong = api.post(lock).as(admin).json(Map.of("reason", "fraud check", "password", "Wrong#Pass2027"))
                .send();
        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.code()).isEqualTo("PASSWORD_INVALID");
        assertThat(api.get("/accounts").as(c).send().status()).as("still unlocked").isEqualTo(200);

        Res locked = api.post(lock).as(admin)
                .json(Map.of("reason", "Suspected fraud, ticket 4411", "password", ADMIN_PASSWORD)).send();
        assertThat(locked.status()).as("%s", locked).isEqualTo(200);
        assertThat(locked.json().path("status").asString()).isEqualTo("LOCKED");
        assertThat(locked.json().path("statusReason").asString()).startsWith("Suspected fraud");
        assertThat(locked.json().path("sessions").size()).isZero();
        assertThat(api.get("/accounts").as(c).send().status()).as("the customer's token dies at once").isEqualTo(401);
        Res refresh = api.post("/auth/refresh").csrf().origin(Api.APP_ORIGIN).refreshCookie(c.refreshCookie()).send();
        assertThat(refresh.status()).as("and so does the refresh cookie").isEqualTo(401);
        Res login = api.post("/auth/login").json(Map.of("email", c.email(), "password", c.password())).send();
        assertThat(login.status()).isEqualTo(403);
        assertThat(login.code()).isEqualTo("ACCOUNT_DISABLED");

        Res unlocked = api.post("/admin/users/" + c.userId() + "/unlock").as(admin)
                .json(Map.of("reason", "Verified with the customer", "password", ADMIN_PASSWORD)).send();
        assertThat(unlocked.status()).as("%s", unlocked).isEqualTo(200);
        assertThat(unlocked.json().path("status").asString()).isEqualTo("ACTIVE");
        assertThat(unlocked.json().path("statusReason").isNull()).isTrue();
        Session back = signInAgain(c);
        assertThat(api.get("/accounts").as(back).send().status()).isEqualTo(200);
    }

    @Test
    void staffCannotActOnThemselvesOrOnAnAdmin() {
        Session admin = newStaff(Role.ADMIN);
        Session otherAdmin = newStaff(Role.ADMIN);
        Res self = api.post("/admin/users/" + admin.userId() + "/lock").as(admin)
                .json(Map.of("reason", "self", "password", ADMIN_PASSWORD)).send();
        assertThat(self.status()).as("%s", self).isIn(403, 404, 422);
        Res ownSessions = api.post("/admin/users/" + admin.userId() + "/sessions/revoke").as(admin).send();
        assertThat(ownSessions.status()).isEqualTo(422);
        assertThat(ownSessions.code()).isEqualTo("OWN_ACCOUNT");
        Res peer = api.post("/admin/users/" + otherAdmin.userId() + "/lock").as(admin)
                .json(Map.of("reason", "test", "password", ADMIN_PASSWORD)).send();
        assertThat(peer.status()).isEqualTo(403);
        assertThat(peer.code()).isEqualTo("TARGET_IS_ADMIN");
        assertThat(api.get("/me").as(otherAdmin).send().status()).isEqualTo(200);

        jdbc.sql("UPDATE users SET status = 'LOCKED', status_reason = 'ops' WHERE id = :id")
                .param("id", otherAdmin.userId()).update();
        Res unlockPeer = api.post("/admin/users/" + otherAdmin.userId() + "/unlock").as(admin)
                .json(Map.of("reason", "test", "password", ADMIN_PASSWORD)).send();
        assertThat(unlockPeer.status()).as("nor undo a lock ops put on one: %s", unlockPeer).isEqualTo(403);
        assertThat(unlockPeer.code()).isEqualTo("TARGET_IS_ADMIN");
        assertThat(jdbc.sql("SELECT status FROM users WHERE id = :id").param("id", otherAdmin.userId())
                .query(String.class).single()).isEqualTo("LOCKED");
    }

    @Test
    void supportCanLookAndSignCustomersOutButNotLockOrReadTheAudit() {
        Session support = newStaff(Role.SUPPORT);
        Session admin = newStaff(Role.ADMIN);
        Session c = newCustomer();

        assertThat(ids(api.get("/admin/users?q=" + c.userId()).as(support).send().json())).containsExactly(c.userId());
        assertThat(api.get("/admin/users?q=" + admin.email()).as(support).send().json().size())
                .as("support doesn't find staff").isZero();
        assertThat(api.get("/admin/users/" + admin.userId()).as(support).send().status())
                .as("nor see an admin").isEqualTo(404);
        Res detail = api.get("/admin/users/" + c.userId()).as(support).send();
        assertThat(detail.status()).isEqualTo(200);
        for (JsonNode s : detail.json().path("sessions").values()) {
            assertThat(s.path("ip").isNull()).as("support doesn't see IPs").isTrue();
        }

        Map<String, String> change = Map.of("reason", "x", "password", ADMIN_PASSWORD);
        assertThat(api.post("/admin/users/" + c.userId() + "/lock").as(support).json(change).send().status())
                .isEqualTo(403);
        assertThat(api.post("/admin/users/" + c.userId() + "/unlock").as(support).json(change).send().status())
                .isEqualTo(403);
        assertThat(api.get("/admin/audit").as(support).send().status()).isEqualTo(403);
        assertThat(api.post("/admin/users/" + admin.userId() + "/sessions/revoke").as(support).send().status())
                .isEqualTo(404);
        assertThat(api.get("/me").as(admin).send().status()).isEqualTo(200);

        Res revoke = api.post("/admin/users/" + c.userId() + "/sessions/revoke").as(support).json(change).send();
        assertThat(revoke.status()).as("%s", revoke).isEqualTo(200);
        assertThat(revoke.json().path("revoked").asInt()).isPositive();
        assertThat(api.get("/accounts").as(c).send().status()).isEqualTo(401);
    }

    @Test
    void signingACustomerOutNeedsAReasonAndTheStaffPassword() {
        Session support = newStaff(Role.SUPPORT);
        Session c = newCustomer();
        String path = "/admin/users/" + c.userId() + "/sessions/revoke";

        Res none = api.post(path).as(support).send();
        assertThat(none.status()).as("%s", none).isEqualTo(400);
        assertThat(none.json().path("fields").has("reason")).as("%s", none).isTrue();
        Res noPassword = api.post(path).as(support).json(Map.of("reason", "Customer reported a lost phone")).send();
        assertThat(noPassword.status()).as("%s", noPassword).isEqualTo(400);
        assertThat(noPassword.json().path("fields").has("password")).as("%s", noPassword).isTrue();
        Res wrong = api.post(path).as(support)
                .json(Map.of("reason", "Customer reported a lost phone", "password", "Not#The-Password1")).send();
        assertThat(wrong.status()).as("%s", wrong).isEqualTo(422);
        assertThat(wrong.code()).isEqualTo("PASSWORD_INVALID");
        assertThat(api.get("/accounts").as(c).send().status()).as("still signed in").isEqualTo(200);
        assertThat(jdbc.sql("SELECT failed_logins FROM users WHERE id = :id").param("id", support.userId())
                .query(Integer.class).single()).as("the wrong password counts toward the staff lockout").isEqualTo(1);

        Res revoke = api.post(path).as(support)
                .json(Map.of("reason", "Customer reported a lost phone", "password", ADMIN_PASSWORD)).send();
        assertThat(revoke.status()).as("%s", revoke).isEqualTo(200);
        assertThat(api.get("/accounts").as(c).send().status()).isEqualTo(401);
        assertThat(jdbc.sql("SELECT details FROM audit_log WHERE action = 'ADMIN_SESSIONS_REVOKE' AND outcome = 'SUCCESS'"
                + " AND subject_user_id = :id").param("id", c.userId()).query(String.class).single())
                .startsWith("reason=Customer reported a lost phone; ");
    }

    @Test
    void everyStaffActionIsAuditedAndTheLogPagesNewestFirst() {
        Session admin = newStaff(Role.ADMIN);
        Session support = newStaff(Role.SUPPORT);
        Session c = newCustomer();
        Map<String, String> change = new HashMap<>(Map.of("reason", "Audit trail test", "password", ADMIN_PASSWORD));
        api.get("/admin/users/" + c.userId()).as(admin).send();
        api.post("/admin/users/" + c.userId() + "/lock").as(support).json(change).send();
        api.post("/admin/users/" + c.userId() + "/lock").as(admin).json(change).send();
        api.post("/admin/users/" + c.userId() + "/unlock").as(admin).json(change).send();
        Session back = signInAgain(c);
        api.post("/admin/users/" + c.userId() + "/sessions/revoke").as(admin).json(change).send();
        assertThat(api.get("/accounts").as(back).send().status()).isEqualTo(401);

        Res page = api.get("/admin/audit?userId=" + c.userId() + "&limit=100").as(admin).send();
        assertThat(page.status()).as("%s", page).isEqualTo(200);
        assertThat(page.header("Cache-Control").orElse("")).contains("no-store");
        List<String> seen = new ArrayList<>();
        List<Long> order = new ArrayList<>();
        for (JsonNode e : page.json().path("events").values()) {
            seen.add(e.path("action").asString() + "/" + e.path("outcome").asString());
            order.add(e.path("id").asLong());
        }
        assertThat(seen).contains("ADMIN_USER_VIEW/SUCCESS", "ADMIN_USER_LOCK/DENIED", "ADMIN_USER_LOCK/SUCCESS",
                "ADMIN_USER_UNLOCK/SUCCESS", "ADMIN_SESSIONS_REVOKE/SUCCESS");
        assertThat(order).isSortedAccordingTo((x, y) -> Long.compare(y, x));
        assertThat(page.text()).doesNotContain(c.email()).doesNotContain(ADMIN_PASSWORD);

        Res p1 = api.get("/admin/audit?limit=2").as(admin).send();
        assertThat(p1.json().path("events").size()).isEqualTo(2);
        long next = p1.json().path("nextBefore").asLong();
        assertThat(next).isPositive();
        Res p2 = api.get("/admin/audit?limit=2&before=" + next).as(admin).send();
        assertThat(p2.json().path("events").values()).allSatisfy(e -> assertThat(e.path("id").asLong()).isLessThan(next));

        Res locks = api.get("/admin/audit?action=ADMIN_USER_LOCK&limit=50").as(admin).send();
        assertThat(locks.json().path("events").values())
                .allSatisfy(e -> assertThat(e.path("action").asString()).isEqualTo("ADMIN_USER_LOCK"));
        for (String bad : List.of("action=drop%20table", "userId=1%27%20or%20%271%27%3D%271", "before=abc",
                "limit=101", "limit=0")) {
            assertThat(api.get("/admin/audit?" + bad).as(admin).send().status()).as(bad).isEqualTo(400);
        }
        Res reads = api.get("/admin/audit?action=ADMIN_AUDIT_READ&limit=5").as(admin).send();
        assertThat(reads.json().path("events").size()).as("reading the log is itself logged").isPositive();
    }

    @Test
    void staffRolesNeverComeFromRegistration() {
        Session c = registerWithoutMpin();
        assertThat(roles(api.get("/me").as(c).send().json())).containsExactly("CUSTOMER");
        Res extra = api.post("/auth/register/otp").json(Map.of("firstName", "Mallory", "lastName", "Iyer",
                "email", uniqueEmail(), "phone", uniquePhone(), "roles", List.of("ADMIN"))).send();
        assertThat(extra.status()).as("unknown fields are refused, not applied: %s", extra).isIn(200, 400);
        if (extra.status() == 200) {
            String challenge = extra.field("challengeId");
            api.post("/auth/register/verify").json(Map.of("challengeId", challenge, "otp", extra.field("devOtp"))).send();
            Res done = api.post("/auth/register").json(Map.of("challengeId", challenge, "password", PASSWORD,
                    "roles", List.of("ADMIN"))).send();
            if (done.status() == 200) {
                assertThat(roles(done.json().path("user"))).containsExactly("CUSTOMER");
            }
        }
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private static List<String> roles(JsonNode user) {
        return user.path("roles").values().stream().map(JsonNode::asString).toList();
    }

    private List<String> find(Session staff, String q) {
        Res r = api.get("/admin/users?limit=50&q=" + URLEncoder.encode(q, StandardCharsets.UTF_8)).as(staff).send();
        assertThat(r.status()).as("q=%s: %s", q, r).isEqualTo(200);
        return ids(r.json());
    }

    private static List<String> ids(JsonNode rows) {
        return rows.values().stream().map(r -> r.path("id").asString()).toList();
    }
}
