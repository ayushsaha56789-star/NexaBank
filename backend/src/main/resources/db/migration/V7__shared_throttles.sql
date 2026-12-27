-- NexaBank schema, version 7: the limits that protect an account move from each API instance's
-- memory to the database, so every running copy shares them and a client can't multiply its
-- allowance by the number of instances.
--
-- Neither table holds an email or user id: `subject` is an HMAC of it under the server key
-- (nexa.crypto.hmac-key). Both are scratch state. Rows are dropped once idle (see
-- AuthCleanupJob), and a missing row means "nothing counted yet".

-- Token buckets for the per-email and per-user rate limits (SharedRateLimiter).
CREATE TABLE rate_buckets (
    rule        VARCHAR(32) NOT NULL,
    subject     CHAR(64)    NOT NULL,
    tokens      DOUBLE      NOT NULL,
    updated_at  DATETIME(6) NOT NULL,
    CONSTRAINT pk_rate_buckets PRIMARY KEY (rule, subject),
    CONSTRAINT ck_rate_buckets_tokens CHECK (tokens >= 0),
    INDEX ix_rate_buckets_updated (updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- Failed sign-ins for emails with no account (LoginLockout), so they lock after the same number
-- of tries as a real account and a lockout doesn't tell an attacker which emails are customers.
CREATE TABLE unknown_login_failures (
    subject       CHAR(64)    NOT NULL,
    failures      INT         NOT NULL,
    locked_until  DATETIME(6) NULL,
    updated_at    DATETIME(6) NOT NULL,
    CONSTRAINT pk_unknown_login_failures PRIMARY KEY (subject),
    CONSTRAINT ck_unknown_login_failures_count CHECK (failures >= 0),
    INDEX ix_unknown_login_failures_updated (updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
