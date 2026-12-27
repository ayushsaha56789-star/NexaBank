package com.nexabank.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import com.nexabank.security.CurrentUser;

/**
 * Runs a money operation at most once per {@code Idempotency-Key}.
 *
 * <p>The app sends a fresh key with every payment and the same key when it retries one (a
 * timeout, a dropped connection). The first request with a key claims it; the action and the
 * key's completion commit in one transaction, so either the money moved and the stored response
 * says so, or neither happened. A retry with the same key and the same request gets the stored
 * response again, byte for byte, with {@code Idempotent-Replayed: true}, and no money moves. The
 * same key with a different request is refused, and a retry while the first is still running
 * gets 409.
 *
 * <p>Keys are per customer and kept for 24 hours. A claim whose request died without cleaning
 * up (the process crashed) can be taken over after two minutes; the takeover moves the claim's
 * timestamp, which works as a fencing token: the original request, if it were somehow still
 * running, can no longer complete the key and rolls back.
 */
@Service
public class IdempotencyService {

    public static final String HEADER = "Idempotency-Key";
    public static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Duration KEEP = Duration.ofHours(24);
    private static final Duration STALE = Duration.ofMinutes(2);
    private static final int ACTION_TIMEOUT_SECONDS = 30;

    private static final String IN_PROGRESS = "IN_PROGRESS";
    private static final String COMPLETED = "COMPLETED";

    private final JdbcClient jdbc;
    private final TransactionTemplate claimTx;
    private final TransactionTemplate actionTx;
    private final JsonMapper json;
    private final JsonMapper canonical;
    private final Clock clock;

    public IdempotencyService(DataSource dataSource, PlatformTransactionManager txManager, JsonMapper json,
            Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.claimTx = new TransactionTemplate(txManager);
        this.claimTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.claimTx.setTimeout(10);
        this.actionTx = new TransactionTemplate(txManager);
        this.actionTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.actionTx.setTimeout(ACTION_TIMEOUT_SECONDS);
        this.json = json;
        this.canonical = json.rebuild()
                .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                .disable(MapperFeature.SORT_CREATOR_PROPERTIES_FIRST)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .build();
        this.clock = clock;
    }

    /**
     * Runs {@code action} once for this customer, key and request.
     *
     * <p>{@code action} runs in a new transaction that this method opens; it must do all its
     * work there (lock, check, move money, audit, publish alerts) and return the response body.
     * Anything that should not be repeated on a replay but is checked per request, such as a
     * step-up token, belongs inside the action: a replay doesn't run it, so it doesn't need a
     * fresh token.
     *
     * @param rawKey    the {@code Idempotency-Key} header as received
     * @param operation a stable name for the endpoint, e.g. "transfer"; part of the fingerprint
     * @param request   the validated request, normalized (amounts at scale 2), as the fingerprint
     * @param status    the HTTP status of a successful response
     */
    public ResponseEntity<String> execute(CurrentUser me, String rawKey, String operation, Object request,
            HttpStatus status, Supplier<?> action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("IdempotencyService.execute must not run inside a transaction");
        }
        String userId = me.userId();
        String key = checkKey(rawKey);
        String hash = fingerprint(operation, request);

        Claim claim = claim(userId, key, hash);
        if (claim.replay() != null) {
            Stored stored = claim.replay();
            return ResponseEntity.status(stored.status())
                    .header(REPLAYED_HEADER, "true")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(stored.body());
        }

        Instant claimedAt = claim.claimedAt();
        try {
            return actionTx.execute(tx -> {
                Object result = action.get();
                String body = json.writeValueAsString(result);
                int done = jdbc.sql("""
                        UPDATE idempotency_keys SET status = 'COMPLETED', response_status = :status, response_body = :body
                        WHERE user_id = :userId AND idem_key = :key AND status = 'IN_PROGRESS' AND created_at = :claimedAt
                        """)
                        .param("status", status.value())
                        .param("body", body)
                        .param("userId", userId)
                        .param("key", key)
                        .param("claimedAt", utc(claimedAt))
                        .update();
                if (done != 1) {
                    // Another request took the claim over: this one must not commit.
                    throw inProgress();
                }
                return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
            });
        } catch (RuntimeException | Error e) {
            release(userId, key, claimedAt, e);
            throw e;
        }
    }

    /** Deletes keys past their 24 hours. For the cleanup job. */
    public int deleteExpired(Instant now) {
        return jdbc.sql("DELETE FROM idempotency_keys WHERE expires_at < :now LIMIT 10000")
                .param("now", utc(now))
                .update();
    }

    // ---------------------------------------------------------------- claiming

    private record Stored(int status, String body) {
    }

    private record Claim(Instant claimedAt, Stored replay) {
    }

    private Claim claim(String userId, String key, String hash) {
        for (int attempt = 0; attempt < 3; attempt++) {
            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            try {
                claimTx.executeWithoutResult(tx -> jdbc.sql("""
                        INSERT INTO idempotency_keys (user_id, idem_key, request_hash, status, created_at, expires_at)
                        VALUES (:userId, :key, :hash, 'IN_PROGRESS', :now, :expires)
                        """)
                        .param("userId", userId)
                        .param("key", key)
                        .param("hash", hash)
                        .param("now", utc(now))
                        .param("expires", utc(now.plus(KEEP)))
                        .update());
                return new Claim(now, null);
            } catch (DuplicateKeyException taken) {
                // The key exists: decide below, in a transaction of its own.
            }
            Optional<Claim> existing = claimTx.execute(tx -> inspect(userId, key, hash, now));
            if (existing != null && existing.isPresent()) {
                return existing.get();
            }
            // The row was deleted in between (it had expired): try the insert again.
        }
        throw inProgress();
    }

    private Optional<Claim> inspect(String userId, String key, String hash, Instant now) {
        Optional<Row> found = jdbc.sql("""
                SELECT request_hash, status, response_status, response_body, created_at, expires_at
                FROM idempotency_keys WHERE user_id = :userId AND idem_key = :key FOR UPDATE
                """)
                .param("userId", userId)
                .param("key", key)
                .query((rs, n) -> new Row(rs.getString("request_hash"), rs.getString("status"),
                        rs.getObject("response_status", Integer.class), rs.getString("response_body"),
                        rs.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        rs.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)))
                .optional();
        if (found.isEmpty()) {
            return Optional.empty();
        }
        Row row = found.get();

        if (!row.expiresAt().isAfter(now)) {
            // Past its 24 hours: the key is free again, for any request.
            jdbc.sql("""
                    UPDATE idempotency_keys SET request_hash = :hash, status = 'IN_PROGRESS', response_status = NULL,
                        response_body = NULL, created_at = :now, expires_at = :expires
                    WHERE user_id = :userId AND idem_key = :key
                    """)
                    .param("hash", hash)
                    .param("now", utc(now))
                    .param("expires", utc(now.plus(KEEP)))
                    .param("userId", userId)
                    .param("key", key)
                    .update();
            return Optional.of(new Claim(now, null));
        }
        if (!MessageDigest.isEqual(row.hash().getBytes(StandardCharsets.US_ASCII),
                hash.getBytes(StandardCharsets.US_ASCII))) {
            throw ApiException.rule("IDEMPOTENCY_KEY_REUSED",
                    "This request key was already used for a different request.");
        }
        if (COMPLETED.equals(row.status()) && row.responseStatus() != null && row.responseBody() != null) {
            return Optional.of(new Claim(null, new Stored(row.responseStatus(), row.responseBody())));
        }
        if (IN_PROGRESS.equals(row.status()) && row.createdAt().isBefore(now.minus(STALE))) {
            // The request that claimed it died: take it over, moving the fencing timestamp.
            int moved = jdbc.sql("""
                    UPDATE idempotency_keys SET created_at = :now
                    WHERE user_id = :userId AND idem_key = :key AND status = 'IN_PROGRESS' AND created_at = :old
                    """)
                    .param("now", utc(now))
                    .param("userId", userId)
                    .param("key", key)
                    .param("old", utc(row.createdAt()))
                    .update();
            if (moved == 1) {
                return Optional.of(new Claim(now, null));
            }
        }
        throw inProgress();
    }

    private record Row(String hash, String status, Integer responseStatus, String responseBody, Instant createdAt,
            Instant expiresAt) {
    }

    /** After a failure: free the key so the customer can retry, unless someone took it over. */
    private void release(String userId, String key, Instant claimedAt, Throwable cause) {
        try {
            claimTx.executeWithoutResult(tx -> jdbc.sql("""
                    DELETE FROM idempotency_keys
                    WHERE user_id = :userId AND idem_key = :key AND status = 'IN_PROGRESS' AND created_at = :claimedAt
                    """)
                    .param("userId", userId)
                    .param("key", key)
                    .param("claimedAt", utc(claimedAt))
                    .update());
        } catch (RuntimeException e) {
            // The claim goes stale and is taken over by the next retry after two minutes.
            log.warn("Could not release an idempotency key after a failed request", e);
            cause.addSuppressed(e);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static String checkKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "This request needs an Idempotency-Key header.");
        }
        String key = raw.strip();
        if (!KEY.matcher(key).matches()) {
            throw ApiException.badRequest("IDEMPOTENCY_KEY_INVALID",
                    "The Idempotency-Key must be 8 to 64 letters, digits, '-' or '_'.");
        }
        return key;
    }

    private String fingerprint(String operation, Object request) {
        String canonicalJson = canonical.writeValueAsString(request);
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] digest = sha.digest((operation + "\n" + canonicalJson).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException inProgress() {
        return ApiException.conflict("REQUEST_IN_PROGRESS",
                "This payment is still being processed. Check your transactions before trying again.");
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
