package com.nexabank.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.nexabank.NexaBankApplication;
import com.nexabank.auth.Phones;
import com.nexabank.auth.Role;
import com.nexabank.auth.User;
import com.nexabank.auth.UserRepository;
import com.nexabank.it.Api.Res;
import com.nexabank.it.Api.Session;
import com.nexabank.security.PasswordHasher;

import tools.jackson.databind.JsonNode;

/**
 * Base of the integration tests: the whole service on a random port against a throwaway MySQL
 * database (see {@link TestDatabase}), with profile {@code test} (application-test.yml) and a
 * clock tests can move forward ({@link TestClock}).
 *
 * <p>All subclasses share one application context and one database, so each test makes its own
 * customers with {@link #newCustomer()} rather than relying on rows another test left behind.
 * Name the classes {@code *IntegrationTest} so Surefire runs them.
 */
@SpringBootTest(classes = { NexaBankApplication.class, IntegrationTestBase.TestBeans.class },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@ExtendWith(TestDatabase.Available.class)
public abstract class IntegrationTestBase {

    /** Every new customer's password and MPIN. */
    public static final String PASSWORD = "Lotus#Harbour2027!";
    public static final String MPIN = "5927";
    /** The staff user application-test.yml bootstraps. */
    public static final String ADMIN_EMAIL = "it.admin@example.com";
    public static final String ADMIN_PASSWORD = "Granite#Vault2027!";

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final List<String> FIRST_NAMES = List.of("Meera", "Kabir", "Ananya", "Rohan", "Ishita", "Vikram");

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }

        @Bean
        @Primary
        TestOtpInbox testOtpInbox() {
            return new TestOtpInbox();
        }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestDatabase.get().ifPresent(db -> {
            registry.add("spring.datasource.url", db::url);
            registry.add("spring.datasource.username", db::user);
            registry.add("spring.datasource.password", db::password);
            registry.add("spring.flyway.user", db::user);
            registry.add("spring.flyway.password", db::password);
        });
    }

    @Value("${local.server.port}")
    private int port;
    @Autowired
    private DataSource dataSource;
    @Autowired
    protected TestClock clock;
    @Autowired
    protected TestOtpInbox inbox;
    @Autowired
    private UserRepository users;
    @Autowired
    private PasswordHasher hasher;
    @Autowired
    private Clock serviceClock;

    protected Api api;
    protected JdbcClient jdbc;

    @BeforeEach
    void setUpClient() {
        api = new Api(port);
        jdbc = JdbcClient.create(dataSource);
        assertThat(serviceClock).as("the service runs on the test clock").isSameAs(clock);
    }

    // ---- customers --------------------------------------------------------------------------------

    /**
     * Registers a new customer (with the demo dataset: accounts, payees, cards, ...) through the
     * real OTP flow, sets MPIN {@link #MPIN} and returns the signed-in session.
     */
    protected Session newCustomer() {
        Session s = registerWithoutMpin();
        Res r = api.post("/me/mpin").as(s).json(Map.of("password", PASSWORD, "newMpin", MPIN)).send();
        assertThat(r.status()).as("set MPIN: %s", r).isEqualTo(204);
        return s;
    }

    /** Registers a new customer who has not set an MPIN yet. */
    protected Session registerWithoutMpin() {
        String email = uniqueEmail();
        String first = FIRST_NAMES.get(SEQ.get() % FIRST_NAMES.size());
        Res start = api.post("/auth/register/otp").json(Map.of("firstName", first, "lastName", "Iyer",
                "email", email, "phone", uniquePhone())).send();
        assertThat(start.status()).as("register/otp: %s", start).isEqualTo(200);
        String challenge = start.field("challengeId");
        Res verify = api.post("/auth/register/verify")
                .json(Map.of("challengeId", challenge, "otp", start.field("devOtp"))).send();
        assertThat(verify.status()).as("register/verify: %s", verify).isEqualTo(204);
        Res done = api.post("/auth/register").json(Map.of("challengeId", challenge, "password", PASSWORD)).send();
        assertThat(done.status()).as("register: %s", done).isEqualTo(200);
        return session(done, email, PASSWORD);
    }

    /**
     * Signs in with password and the code of the challenge: its devOtp, or for staff (whose code
     * the API never returns) the code in the {@link TestOtpInbox}.
     */
    protected Session signIn(String email, String password) {
        Res login = api.post("/auth/login").json(Map.of("email", email, "password", password)).send();
        assertThat(login.status()).as("login: %s", login).isEqualTo(200);
        String code = login.field("devOtp");
        if (code == null) {
            code = inbox.lastCodeFor(email).orElseThrow(() -> new AssertionError("no code sent to " + email));
        }
        Res verify = api.post("/auth/otp/verify")
                .json(Map.of("challengeId", login.field("challengeId"), "otp", code)).send();
        assertThat(verify.status()).as("otp/verify: %s", verify).isEqualTo(200);
        return session(verify, email, password);
    }

    /** A new sign-in (session) for an existing customer, as from a second device. */
    protected Session signInAgain(Session s) {
        return signIn(s.email(), s.password());
    }

    private Session session(Res r, String email, String password) {
        String userId = Res.str(r.json().path("user").path("id"));
        String token = r.field("accessToken");
        assertThat(token).as("access token in %s", r).isNotBlank();
        return new Session(userId, email, password, token, r.refreshCookie().orElseThrow(
                () -> new AssertionError("no refresh cookie in " + r.headers().allValues("Set-Cookie"))));
    }

    // ---- staff ------------------------------------------------------------------------------------

    /**
     * A new staff user with these roles, made directly in the database as an operator would
     * (staff accounts never come from registration), then signed in.
     */
    protected Session newStaff(Role... roles) {
        String email = "staff." + SEQ.incrementAndGet() + "." + UUID.randomUUID().toString().substring(0, 8)
                + "@example.com";
        users.saveAndFlush(new User(email, Phones.require("phone", uniquePhone()), "Staff", "Member", hasher.hash(ADMIN_PASSWORD),
                EnumSet.of(roles[0], roles), clock.instant()));
        return signIn(email, ADMIN_PASSWORD);
    }

    // ---- MPIN step-up and accounts ------------------------------------------------------------------

    /** A step-up token for {@code purpose} (PAYMENT, CARD_REVEAL, CARD_BLOCK, CARD_CONTROLS). */
    protected String stepUp(Session s, String purpose) {
        Res r = api.post("/me/mpin/verify").as(s).json(Map.of("mpin", MPIN, "purpose", purpose)).send();
        assertThat(r.status()).as("mpin/verify %s: %s", purpose, r).isEqualTo(200);
        return r.field("stepUpToken");
    }

    protected JsonNode snapshot(Session s) {
        Res r = api.get("/me/snapshot").as(s).send();
        assertThat(r.status()).as("snapshot: %s", r).isEqualTo(200);
        return r.json();
    }

    /** The customer's primary savings account. */
    protected JsonNode primaryAccount(Session s) {
        Res r = api.get("/accounts").as(s).send();
        assertThat(r.status()).as("accounts: %s", r).isEqualTo(200);
        for (JsonNode a : r.json().values()) {
            if (a.path("primary").asBoolean() && "savings".equals(Res.str(a.path("type")))) {
                return a;
            }
        }
        throw new AssertionError("no primary savings account in " + r);
    }

    protected BigDecimal balance(String accountId) {
        return jdbc.sql("SELECT balance FROM accounts WHERE id = :id").param("id", accountId)
                .query(BigDecimal.class).single();
    }

    protected static String idempotencyKey() {
        return "it-" + UUID.randomUUID().toString().replace("-", "");
    }

    protected static String uniqueEmail() {
        return "it." + SEQ.incrementAndGet() + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.org";
    }

    protected static String uniquePhone() {
        return "9" + String.format("%09d", ThreadLocalRandom.current().nextInt(1_000_000_000));
    }
}
