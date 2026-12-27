package com.nexabank.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.nexabank.common.ApiException;
import com.nexabank.config.NexaProperties;

/**
 * Argon2id hashing for passwords and MPINs, in the standard PHC string format
 * {@code $argon2id$v=19$m=19456,t=2,p=1$<salt>$<hash>}.
 *
 * <p>The defaults are OWASP's recommended minimum (19 MiB, 2 passes, 1 lane). Each hash holds
 * that much memory, so a semaphore caps how many run at once: a burst of logins queues instead
 * of exhausting the heap. The parameters are read back from each stored hash, so raising them
 * later still verifies old hashes, and {@link #needsRehash} tells the caller to upgrade one.
 *
 * <p>An MPIN has only 10,000 values, so a stolen hash could be brute-forced whatever the cost.
 * Its input is therefore first keyed with the server HMAC key (a "pepper") and bound to the user
 * id: without the key, which is not in the database, the hashes are useless.
 */
@Service
public class PasswordHasher {

    private static final Pattern PHC = Pattern.compile(
            "^\\$argon2id\\$v=19\\$m=(\\d{1,7}),t=(\\d{1,3}),p=(\\d{1,2})\\$([A-Za-z0-9+/]{16,})\\$([A-Za-z0-9+/]{32,})$");
    private static final String MPIN_PREFIX = "p1$";
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private static final Base64.Encoder B64 = Base64.getEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getDecoder();

    private final SecureRandom random = new SecureRandom();
    private final int memoryKib;
    private final int iterations;
    private final int parallelism;
    private final Semaphore permits;
    private final CryptoService crypto;
    /** A real hash of a random secret, verified when the account doesn't exist (same timing). */
    private final String dummyHash;

    public PasswordHasher(NexaProperties props, CryptoService crypto) {
        NexaProperties.PasswordHashing p = props.passwordHashing();
        if (p.memoryKib() < 1024 || p.iterations() < 1 || p.parallelism() < 1 || p.maxConcurrent() < 1) {
            throw new IllegalStateException("nexa.password-hashing parameters are too weak");
        }
        this.memoryKib = p.memoryKib();
        this.iterations = p.iterations();
        this.parallelism = p.parallelism();
        this.permits = new Semaphore(p.maxConcurrent(), true);
        this.crypto = crypto;
        this.dummyHash = hash(com.nexabank.common.Ids.secret(18));
    }

    // ---- passwords -----------------------------------------------------------------------------

    public String hash(String password) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        byte[] out = derive(password, salt, memoryKib, iterations, parallelism);
        return "$argon2id$v=19$m=" + memoryKib + ",t=" + iterations + ",p=" + parallelism + "$"
                + B64.encodeToString(salt) + "$" + B64.encodeToString(out);
    }

    /** Checks {@code password} against a stored hash. A malformed hash never matches. */
    public boolean matches(String password, String encoded) {
        if (password == null || encoded == null) {
            return false;
        }
        Matcher m = PHC.matcher(encoded);
        if (!m.matches()) {
            return false;
        }
        int mem = Integer.parseInt(m.group(1));
        int t = Integer.parseInt(m.group(2));
        int par = Integer.parseInt(m.group(3));
        if (mem < 1024 || mem > 1_048_576 || t < 1 || t > 20 || par < 1 || par > 16) {
            return false;
        }
        byte[] salt = B64D.decode(m.group(4));
        byte[] expected = B64D.decode(m.group(5));
        byte[] actual = derive(password, salt, mem, t, par, expected.length);
        return MessageDigest.isEqual(expected, actual);
    }

    /** Spends the same time as a real check, for accounts that don't exist. Always false. */
    public boolean dummyMatch(String password) {
        matches(password == null ? "" : password, dummyHash);
        return false;
    }

    /** True if the stored hash used weaker parameters than the current ones. */
    public boolean needsRehash(String encoded) {
        Matcher m = encoded == null ? null : PHC.matcher(encoded);
        if (m == null || !m.matches()) {
            return true;
        }
        return Integer.parseInt(m.group(1)) < memoryKib || Integer.parseInt(m.group(2)) < iterations;
    }

    // ---- MPINs ---------------------------------------------------------------------------------

    public String hashMpin(String userId, String mpin) {
        return MPIN_PREFIX + hash(pepper(userId, mpin));
    }

    public boolean matchesMpin(String userId, String mpin, String stored) {
        if (stored == null || !stored.startsWith(MPIN_PREFIX)) {
            return false;
        }
        return matches(pepper(userId, mpin), stored.substring(MPIN_PREFIX.length()));
    }

    private String pepper(String userId, String mpin) {
        return crypto.hmacHex("mpin", userId + ":" + mpin);
    }

    // ---- Argon2 --------------------------------------------------------------------------------

    private byte[] derive(String password, byte[] salt, int mem, int t, int par) {
        return derive(password, salt, mem, t, par, HASH_BYTES);
    }

    private byte[] derive(String password, byte[] salt, int mem, int t, int par, int length) {
        boolean acquired = false;
        try {
            acquired = permits.tryAcquire(10, TimeUnit.SECONDS);
            if (!acquired) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "BUSY",
                        "We're very busy right now. Please try again in a moment.");
            }
            Argon2Parameters params = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withMemoryAsKB(mem)
                    .withIterations(t)
                    .withParallelism(par)
                    .withSalt(salt)
                    .build();
            Argon2BytesGenerator gen = new Argon2BytesGenerator();
            gen.init(params);
            byte[] out = new byte[length];
            byte[] pw = password.getBytes(StandardCharsets.UTF_8);
            try {
                gen.generateBytes(pw, out);
            } finally {
                Arrays.fill(pw, (byte) 0);
            }
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "BUSY", "Please try again in a moment.");
        } finally {
            if (acquired) {
                permits.release();
            }
        }
    }
}
