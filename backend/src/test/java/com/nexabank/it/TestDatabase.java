package com.nexabank.it;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.Optional;
import java.security.SecureRandom;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.mysql.MySQLContainer;

/**
 * The MySQL database the integration tests run against, created once per test JVM.
 *
 * <ul>
 *   <li>{@code NEXA_TEST_MYSQL_URL} set (a server URL such as
 *       {@code jdbc:mysql://127.0.0.1:3307/?sslMode=DISABLED}, with {@code NEXA_TEST_MYSQL_USER}
 *       and {@code NEXA_TEST_MYSQL_PASSWORD}): a new database {@code nexabank_it_<random>} is
 *       created on that server and dropped when the JVM exits. Two test runs never share one.
 *       The user needs CREATE and DROP; never point this at a server holding real data.</li>
 *   <li>Otherwise, if Docker is running: a throwaway MySQL container (Testcontainers).</li>
 *   <li>Otherwise the integration tests are skipped, so {@code mvn test} still passes.</li>
 * </ul>
 */
final class TestDatabase {

    static final String URL_ENV = "NEXA_TEST_MYSQL_URL";
    static final String USER_ENV = "NEXA_TEST_MYSQL_USER";
    static final String PASSWORD_ENV = "NEXA_TEST_MYSQL_PASSWORD";
    private static final String MYSQL_IMAGE = "mysql:8.4";
    private static final String TIME_ZONE_PARAMS = "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true";

    record Target(String url, String user, String password, String description) {
        @Override
        public String toString() {
            return "Target[" + description + "]";
        }
    }

    private static Optional<Target> target;
    private static String unavailableReason;

    private TestDatabase() {
    }

    static synchronized Optional<Target> get() {
        if (target == null) {
            target = resolve();
        }
        return target;
    }

    /**
     * One more empty database on the same server, with no schema and dropped like the main one:
     * for a test that runs the migrations itself.
     */
    static Target another() {
        Target main = get().orElseThrow(() -> new IllegalStateException("No MySQL: " + unavailableReason));
        int q = main.url().indexOf('?');
        String path = q < 0 ? main.url() : main.url().substring(0, q);
        String params = q < 0 ? "" : main.url().substring(q);
        return createOnServer(path.substring(0, path.lastIndexOf('/')) + "/" + params, main.user(), main.password());
    }

    private static Optional<Target> resolve() {
        String serverUrl = System.getenv(URL_ENV);
        if (serverUrl != null && !serverUrl.isBlank()) {
            return Optional.of(createOnServer(serverUrl.trim(), env(USER_ENV, "root"), env(PASSWORD_ENV, "")));
        }
        try {
            if (DockerClientFactory.instance().isDockerAvailable()) {
                MySQLContainer mysql = new MySQLContainer(MYSQL_IMAGE).withDatabaseName("nexabank")
                        .withUrlParam("connectionTimeZone", "UTC")
                        .withUrlParam("forceConnectionTimeZoneToSession", "true");
                mysql.start();
                return Optional.of(new Target(mysql.getJdbcUrl(), "root", mysql.getPassword(),
                        "Testcontainers " + MYSQL_IMAGE));
            }
        } catch (RuntimeException e) {
            unavailableReason = "Docker is not usable: " + e.getMessage();
            return Optional.empty();
        }
        unavailableReason = "set " + URL_ENV + " (a MySQL server for throwaway databases) or start Docker";
        return Optional.empty();
    }

    private static Target createOnServer(String serverUrl, String user, String password) {
        byte[] suffix = new byte[4];
        new SecureRandom().nextBytes(suffix);
        String name = "nexabank_it_" + HexFormat.of().formatHex(suffix);
        int q = serverUrl.indexOf('?');
        String base = (q < 0 ? serverUrl : serverUrl.substring(0, q)).replaceAll("/+$", "");
        String params = q < 0 ? "" : serverUrl.substring(q + 1);
        if (!base.matches("jdbc:mysql://[^/]+")) {
            throw new IllegalStateException(URL_ENV + " must name a server with no database, e.g. "
                    + "jdbc:mysql://127.0.0.1:3307/?sslMode=DISABLED");
        }
        String serverOnly = base + "/" + (params.isEmpty() ? "" : "?" + params);
        try (Connection c = DriverManager.getConnection(serverOnly, user, password);
                Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + name + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create the test database on " + base + ": " + e.getMessage(), e);
        }
        if (!"1".equals(System.getenv("NEXA_TEST_KEEP_DB"))) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try (Connection c = DriverManager.getConnection(serverOnly, user, password);
                        Statement s = c.createStatement()) {
                    s.execute("DROP DATABASE IF EXISTS " + name);
                } catch (SQLException ignored) {
                    // The JVM is exiting; a leftover nexabank_it_* database is harmless.
                }
            }, "drop-" + name));
        }
        String all = params.isEmpty() ? TIME_ZONE_PARAMS
                : params.contains("connectionTimeZone") ? params : params + "&" + TIME_ZONE_PARAMS;
        return new Target(base + "/" + name + "?" + all, user, password, name + " on " + base);
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null ? fallback : v;
    }

    /** Skips the integration tests when there is no MySQL to run them on. */
    static final class Available implements ExecutionCondition {
        @Override
        public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
            return get().isPresent()
                    ? ConditionEvaluationResult.enabled("MySQL: " + get().get().description())
                    : ConditionEvaluationResult.disabled("No MySQL for integration tests: " + unavailableReason);
        }
    }
}
