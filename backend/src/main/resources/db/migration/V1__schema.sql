-- NexaBank schema, version 1.
--
-- Conventions:
--   * Ids are server-generated strings with a type prefix (usr_, acc_, txn_, pay_, crd_, bil_,
--     gol_, ntf_, ses_, chl_, upc_): VARCHAR(32).
--   * Money is DECIMAL(15,2), never floating point. Rates are DECIMAL(5,2).
--   * Times are DATETIME(6) in UTC. Calendar dates (dob, opened_on, ...) are DATE.
--   * Enum-like columns hold the frontend's exact values and are pinned by CHECK constraints.
--   * Every customer-owned row carries user_id; the API scopes every query by it.
--   * transactions and audit_log are append-only: the application never updates or deletes
--     them, and db/grant-app-privileges.sql gives the runtime user INSERT and SELECT only.
--   * Secrets are never stored in clear: passwords, MPINs, OTPs, refresh and step-up tokens are
--     hashed; the tax id (PAN) and card numbers are AES-GCM encrypted (*_enc columns).

CREATE TABLE users (
    id                   VARCHAR(32)  NOT NULL,
    email                VARCHAR(254) NOT NULL,
    phone                VARCHAR(20)  NOT NULL,
    first_name           VARCHAR(60)  NOT NULL,
    last_name            VARCHAR(60)  NOT NULL,
    password_hash        VARCHAR(255) NOT NULL,
    status               VARCHAR(16)  NOT NULL,
    status_reason        VARCHAR(200) NULL,
    failed_logins        INT          NOT NULL DEFAULT 0,
    locked_until         DATETIME(6)  NULL,
    mpin_hash            VARCHAR(255) NULL,
    mpin_failed          INT          NOT NULL DEFAULT 0,
    mpin_locked_until    DATETIME(6)  NULL,
    password_changed_at  DATETIME(6)  NOT NULL,
    last_login_at        DATETIME(6)  NULL,
    created_at           DATETIME(6)  NOT NULL,
    updated_at           DATETIME(6)  NOT NULL,
    CONSTRAINT pk_users PRIMARY KEY (id),
    CONSTRAINT uq_users_email UNIQUE (email),
    CONSTRAINT ck_users_status CHECK (status IN ('ACTIVE', 'LOCKED', 'DISABLED')),
    CONSTRAINT ck_users_counters CHECK (failed_logins >= 0 AND mpin_failed >= 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE user_roles (
    user_id  VARCHAR(32) NOT NULL,
    role     VARCHAR(16) NOT NULL,
    CONSTRAINT pk_user_roles PRIMARY KEY (user_id, role),
    CONSTRAINT fk_user_roles_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_user_roles_role CHECK (role IN ('CUSTOMER', 'SUPPORT', 'ADMIN'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- KYC and contact profile of a customer (staff users have none).
CREATE TABLE customer_profiles (
    user_id       VARCHAR(32)  NOT NULL,
    customer_id   VARCHAR(16)  NOT NULL,
    dob           DATE         NULL,
    pan_enc       VARCHAR(255) NULL,
    address       VARCHAR(200) NOT NULL DEFAULT '',
    city          VARCHAR(100) NOT NULL DEFAULT '',
    upi_handle    VARCHAR(64)  NOT NULL,
    kyc_status    VARCHAR(16)  NOT NULL,
    tier          VARCHAR(16)  NOT NULL,
    member_since  DATE         NOT NULL,
    updated_at    DATETIME(6)  NOT NULL,
    CONSTRAINT pk_customer_profiles PRIMARY KEY (user_id),
    CONSTRAINT fk_customer_profiles_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT uq_customer_profiles_customer_id UNIQUE (customer_id),
    CONSTRAINT uq_customer_profiles_upi UNIQUE (upi_handle),
    CONSTRAINT ck_customer_profiles_kyc CHECK (kyc_status IN ('verified', 'pending')),
    CONSTRAINT ck_customer_profiles_tier CHECK (tier IN ('Classic', 'Premier', 'Private'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- One row per signed-in device. Access tokens carry the session id and are refused once the
-- session is revoked or expired, so sign-out takes effect immediately.
CREATE TABLE sessions (
    id             VARCHAR(32)  NOT NULL,
    user_id        VARCHAR(32)  NOT NULL,
    created_at     DATETIME(6)  NOT NULL,
    last_seen_at   DATETIME(6)  NOT NULL,
    idle_expires_at DATETIME(6) NOT NULL,
    expires_at     DATETIME(6)  NOT NULL,
    revoked_at     DATETIME(6)  NULL,
    revoke_reason  VARCHAR(32)  NULL,
    ip             VARCHAR(45)  NULL,
    user_agent     VARCHAR(255) NULL,
    device         VARCHAR(100) NULL,
    CONSTRAINT pk_sessions PRIMARY KEY (id),
    CONSTRAINT fk_sessions_user FOREIGN KEY (user_id) REFERENCES users (id),
    INDEX ix_sessions_user (user_id, revoked_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- Opaque refresh tokens, stored as SHA-256 hex. Each use rotates the token; presenting an
-- already-rotated token (outside a short grace window) revokes the whole session.
CREATE TABLE refresh_tokens (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    session_id  VARCHAR(32)  NOT NULL,
    token_hash  VARCHAR(64)  NOT NULL,
    created_at  DATETIME(6)  NOT NULL,
    expires_at  DATETIME(6)  NOT NULL,
    rotated_at  DATETIME(6)  NULL,
    CONSTRAINT pk_refresh_tokens PRIMARY KEY (id),
    CONSTRAINT uq_refresh_tokens_hash UNIQUE (token_hash),
    CONSTRAINT fk_refresh_tokens_session FOREIGN KEY (session_id) REFERENCES sessions (id),
    INDEX ix_refresh_tokens_session (session_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- One-time passcodes for sign-in and registration. code_hash is an HMAC of the code under a
-- server key, so a leaked table can't be brute-forced offline.
CREATE TABLE otp_challenges (
    id            VARCHAR(32)  NOT NULL,
    purpose       VARCHAR(16)  NOT NULL,
    user_id       VARCHAR(32)  NULL,
    email         VARCHAR(254) NULL,
    phone         VARCHAR(20)  NULL,
    first_name    VARCHAR(60)  NULL,
    last_name     VARCHAR(60)  NULL,
    code_hash     VARCHAR(64)  NOT NULL,
    attempts      INT          NOT NULL DEFAULT 0,
    send_count    INT          NOT NULL DEFAULT 1,
    created_at    DATETIME(6)  NOT NULL,
    last_sent_at  DATETIME(6)  NOT NULL,
    expires_at    DATETIME(6)  NOT NULL,
    verified_at   DATETIME(6)  NULL,
    consumed_at   DATETIME(6)  NULL,
    ip            VARCHAR(45)  NULL,
    CONSTRAINT pk_otp_challenges PRIMARY KEY (id),
    CONSTRAINT fk_otp_challenges_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_otp_challenges_purpose CHECK (purpose IN ('LOGIN', 'REGISTER')),
    CONSTRAINT ck_otp_challenges_counts CHECK (attempts >= 0 AND send_count >= 1),
    INDEX ix_otp_challenges_email (email, created_at),
    INDEX ix_otp_challenges_user (user_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- Short-lived, single-use proof that the customer just entered their MPIN, bound to the
-- session and to one purpose (PAYMENT, CARD_REVEAL, CARD_BLOCK).
CREATE TABLE step_up_tokens (
    token_hash  VARCHAR(64)  NOT NULL,
    user_id     VARCHAR(32)  NOT NULL,
    session_id  VARCHAR(32)  NOT NULL,
    purpose     VARCHAR(16)  NOT NULL,
    created_at  DATETIME(6)  NOT NULL,
    expires_at  DATETIME(6)  NOT NULL,
    used_at     DATETIME(6)  NULL,
    CONSTRAINT pk_step_up_tokens PRIMARY KEY (token_hash),
    CONSTRAINT fk_step_up_tokens_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_step_up_tokens_session FOREIGN KEY (session_id) REFERENCES sessions (id),
    CONSTRAINT ck_step_up_tokens_purpose CHECK (purpose IN ('PAYMENT', 'CARD_REVEAL', 'CARD_BLOCK')),
    INDEX ix_step_up_tokens_expiry (expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE accounts (
    id               VARCHAR(32)   NOT NULL,
    user_id          VARCHAR(32)   NOT NULL,
    type             VARCHAR(16)   NOT NULL,
    name             VARCHAR(80)   NOT NULL,
    number           VARCHAR(20)   NOT NULL,
    ifsc             VARCHAR(11)   NOT NULL,
    branch           VARCHAR(100)  NOT NULL,
    balance          DECIMAL(15,2) NOT NULL,
    interest_rate    DECIMAL(5,2)  NOT NULL,
    opened_on        DATE          NOT NULL,
    nominee          VARCHAR(100)  NOT NULL DEFAULT '',
    term_months      INT           NULL,
    maturity_date    DATE          NULL,
    maturity_amount  DECIMAL(15,2) NULL,
    is_primary       BOOLEAN       NOT NULL DEFAULT FALSE,
    status           VARCHAR(16)   NOT NULL,
    created_at       DATETIME(6)   NOT NULL,
    updated_at       DATETIME(6)   NOT NULL,
    version          BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT pk_accounts PRIMARY KEY (id),
    CONSTRAINT fk_accounts_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT uq_accounts_number UNIQUE (number),
    CONSTRAINT ck_accounts_type CHECK (type IN ('savings', 'salary', 'fixed-deposit', 'current')),
    CONSTRAINT ck_accounts_status CHECK (status IN ('active', 'closed')),
    CONSTRAINT ck_accounts_balance CHECK (balance >= 0),
    CONSTRAINT ck_accounts_rate CHECK (interest_rate >= 0 AND interest_rate < 100),
    CONSTRAINT ck_accounts_term CHECK (term_months IS NULL OR term_months BETWEEN 1 AND 120),
    INDEX ix_accounts_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- The account journal: one immutable row per credit or debit. balance_after is the account
-- balance right after the posting (null for imported demo history).
CREATE TABLE transactions (
    id             VARCHAR(32)   NOT NULL,
    user_id        VARCHAR(32)   NOT NULL,
    account_id     VARCHAR(32)   NOT NULL,
    posted_at      DATETIME(6)   NOT NULL,
    direction      VARCHAR(6)    NOT NULL,
    amount         DECIMAL(15,2) NOT NULL,
    balance_after  DECIMAL(15,2) NULL,
    kind           VARCHAR(16)   NOT NULL,
    title          VARCHAR(120)  NOT NULL,
    subtitle       VARCHAR(160)  NOT NULL DEFAULT '',
    category       VARCHAR(16)   NOT NULL,
    mode           VARCHAR(12)   NOT NULL,
    status         VARCHAR(8)    NOT NULL,
    reference      VARCHAR(32)   NOT NULL,
    note           VARCHAR(140)  NULL,
    related_id     VARCHAR(32)   NULL,
    created_at     DATETIME(6)   NOT NULL,
    CONSTRAINT pk_transactions PRIMARY KEY (id),
    CONSTRAINT fk_transactions_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_transactions_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT ck_transactions_direction CHECK (direction IN ('credit', 'debit')),
    CONSTRAINT ck_transactions_amount CHECK (amount > 0),
    CONSTRAINT ck_transactions_balance CHECK (balance_after IS NULL OR balance_after >= 0),
    CONSTRAINT ck_transactions_kind CHECK (kind IN ('SEED', 'TRANSFER', 'ADD_MONEY', 'BILL_PAYMENT',
        'CARD_PAYMENT', 'GOAL_FUNDING', 'GOAL_REFUND', 'DEPOSIT_OPENING', 'DEPOSIT_FUNDING')),
    CONSTRAINT ck_transactions_category CHECK (category IN ('food', 'groceries', 'shopping', 'travel',
        'bills', 'entertainment', 'rent', 'investments', 'health', 'fuel', 'transfers', 'income')),
    CONSTRAINT ck_transactions_mode CHECK (mode IN ('UPI', 'IMPS', 'NEFT', 'RTGS', 'Card', 'Auto-debit', 'ATM')),
    CONSTRAINT ck_transactions_status CHECK (status IN ('success', 'pending', 'failed')),
    INDEX ix_transactions_user_time (user_id, posted_at),
    INDEX ix_transactions_account_time (account_id, posted_at),
    INDEX ix_transactions_related (user_id, related_id, posted_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- Saved beneficiaries. created_at starts the 24-hour cooling period for a new payee.
CREATE TABLE payees (
    id              VARCHAR(32)  NOT NULL,
    user_id         VARCHAR(32)  NOT NULL,
    name            VARCHAR(80)  NOT NULL,
    nickname        VARCHAR(40)  NULL,
    bank            VARCHAR(60)  NOT NULL,
    account_number  VARCHAR(20)  NOT NULL,
    ifsc            VARCHAR(11)  NOT NULL,
    upi_id          VARCHAR(64)  NULL,
    favourite       BOOLEAN      NOT NULL DEFAULT FALSE,
    last_paid       DATETIME(6)  NULL,
    created_at      DATETIME(6)  NOT NULL,
    updated_at      DATETIME(6)  NOT NULL,
    CONSTRAINT pk_payees PRIMARY KEY (id),
    CONSTRAINT fk_payees_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT uq_payees_account UNIQUE (user_id, account_number, ifsc)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE upi_contacts (
    id          VARCHAR(32)  NOT NULL,
    user_id     VARCHAR(32)  NOT NULL,
    name        VARCHAR(80)  NOT NULL,
    upi_id      VARCHAR(64)  NOT NULL,
    hue         INT          NOT NULL,
    last_paid   DATETIME(6)  NULL,
    created_at  DATETIME(6)  NOT NULL,
    CONSTRAINT pk_upi_contacts PRIMARY KEY (id),
    CONSTRAINT fk_upi_contacts_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT uq_upi_contacts_upi UNIQUE (user_id, upi_id),
    CONSTRAINT ck_upi_contacts_hue CHECK (hue BETWEEN 0 AND 359)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- Cards. The full card number is only stored encrypted (pan_enc); there is no CVV column:
-- the CVV is derived on demand with a server key, as an HSM would.
CREATE TABLE cards (
    id                 VARCHAR(32)   NOT NULL,
    user_id            VARCHAR(32)   NOT NULL,
    kind               VARCHAR(8)    NOT NULL,
    name               VARCHAR(60)   NOT NULL,
    network            VARCHAR(12)   NOT NULL,
    pan_enc            VARCHAR(255)  NOT NULL,
    last4              VARCHAR(4)    NOT NULL,
    holder             VARCHAR(80)   NOT NULL,
    expiry             VARCHAR(5)    NOT NULL,
    theme              VARCHAR(12)   NOT NULL,
    credit_limit       DECIMAL(15,2) NOT NULL,
    used               DECIMAL(15,2) NOT NULL DEFAULT 0,
    daily_limit        DECIMAL(15,2) NOT NULL,
    reward_points      INT           NULL,
    due_date           DATETIME(6)   NULL,
    min_due            DECIMAL(15,2) NULL,
    frozen             BOOLEAN       NOT NULL DEFAULT FALSE,
    ctl_online         BOOLEAN       NOT NULL DEFAULT TRUE,
    ctl_international  BOOLEAN       NOT NULL DEFAULT FALSE,
    ctl_contactless    BOOLEAN       NOT NULL DEFAULT TRUE,
    ctl_atm            BOOLEAN       NOT NULL DEFAULT TRUE,
    linked_account_id  VARCHAR(32)   NULL,
    status             VARCHAR(8)    NOT NULL,
    blocked_reason     VARCHAR(40)   NULL,
    blocked_on         DATETIME(6)   NULL,
    created_at         DATETIME(6)   NOT NULL,
    updated_at         DATETIME(6)   NOT NULL,
    version            BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT pk_cards PRIMARY KEY (id),
    CONSTRAINT fk_cards_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_cards_account FOREIGN KEY (linked_account_id) REFERENCES accounts (id),
    CONSTRAINT ck_cards_kind CHECK (kind IN ('credit', 'debit', 'virtual')),
    CONSTRAINT ck_cards_network CHECK (network IN ('visa', 'rupay', 'mastercard')),
    CONSTRAINT ck_cards_theme CHECK (theme IN ('aurora', 'obsidian', 'mint')),
    CONSTRAINT ck_cards_status CHECK (status IN ('active', 'blocked')),
    CONSTRAINT ck_cards_money CHECK (credit_limit >= 0 AND used >= 0 AND daily_limit >= 0
        AND (min_due IS NULL OR min_due >= 0) AND (reward_points IS NULL OR reward_points >= 0)),
    INDEX ix_cards_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE billers (
    id               VARCHAR(32)   NOT NULL,
    user_id          VARCHAR(32)   NOT NULL,
    category         VARCHAR(16)   NOT NULL,
    provider         VARCHAR(80)   NOT NULL,
    consumer_number  VARCHAR(40)   NOT NULL,
    nickname         VARCHAR(40)   NOT NULL DEFAULT '',
    amount_due       DECIMAL(15,2) NOT NULL DEFAULT 0,
    due_date         DATETIME(6)   NOT NULL,
    status           VARCHAR(8)    NOT NULL,
    autopay          BOOLEAN       NOT NULL DEFAULT FALSE,
    created_at       DATETIME(6)   NOT NULL,
    updated_at       DATETIME(6)   NOT NULL,
    version          BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT pk_billers PRIMARY KEY (id),
    CONSTRAINT fk_billers_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT uq_billers_consumer UNIQUE (user_id, category, provider, consumer_number),
    CONSTRAINT ck_billers_category CHECK (category IN ('electricity', 'mobile', 'broadband', 'dth', 'gas',
        'water', 'insurance', 'fastag', 'credit-card', 'education')),
    CONSTRAINT ck_billers_status CHECK (status IN ('due', 'overdue', 'paid')),
    CONSTRAINT ck_billers_amount CHECK (amount_due >= 0),
    INDEX ix_billers_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- Savings goals hold money: saved is moved out of an account by a GOAL_FUNDING debit and back
-- by a GOAL_REFUND credit.
CREATE TABLE savings_goals (
    id           VARCHAR(32)   NOT NULL,
    user_id      VARCHAR(32)   NOT NULL,
    name         VARCHAR(60)   NOT NULL,
    icon         VARCHAR(30)   NOT NULL,
    target       DECIMAL(15,2) NOT NULL,
    saved        DECIMAL(15,2) NOT NULL DEFAULT 0,
    target_date  DATE          NOT NULL,
    theme        VARCHAR(8)    NOT NULL,
    monthly      DECIMAL(15,2) NOT NULL DEFAULT 0,
    created_on   DATE          NOT NULL,
    created_at   DATETIME(6)   NOT NULL,
    updated_at   DATETIME(6)   NOT NULL,
    version      BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT pk_savings_goals PRIMARY KEY (id),
    CONSTRAINT fk_savings_goals_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_savings_goals_theme CHECK (theme IN ('violet', 'mint', 'sunset', 'ocean', 'gold')),
    CONSTRAINT ck_savings_goals_money CHECK (target > 0 AND saved >= 0 AND monthly >= 0),
    INDEX ix_savings_goals_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE notifications (
    id          VARCHAR(32)  NOT NULL,
    user_id     VARCHAR(32)  NOT NULL,
    kind        VARCHAR(8)   NOT NULL,
    title       VARCHAR(100) NOT NULL,
    body        VARCHAR(300) NOT NULL,
    created_at  DATETIME(6)  NOT NULL,
    is_read     BOOLEAN      NOT NULL DEFAULT FALSE,
    link        VARCHAR(100) NULL,
    CONSTRAINT pk_notifications PRIMARY KEY (id),
    CONSTRAINT fk_notifications_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_notifications_kind CHECK (kind IN ('credit', 'debit', 'security', 'offer', 'reminder', 'info')),
    INDEX ix_notifications_user_time (user_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE budgets (
    user_id   VARCHAR(32)   NOT NULL,
    category  VARCHAR(16)   NOT NULL,
    amount    DECIMAL(15,2) NOT NULL,
    CONSTRAINT pk_budgets PRIMARY KEY (user_id, category),
    CONSTRAINT fk_budgets_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_budgets_category CHECK (category IN ('food', 'groceries', 'shopping', 'travel',
        'bills', 'entertainment', 'rent', 'investments', 'health', 'fuel', 'transfers', 'income')),
    CONSTRAINT ck_budgets_amount CHECK (amount >= 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- Idempotency-Key records for money-moving requests: a retried request gets the stored
-- response instead of moving money twice.
CREATE TABLE idempotency_keys (
    user_id          VARCHAR(32)  NOT NULL,
    idem_key         VARCHAR(64)  NOT NULL,
    request_hash     VARCHAR(64)  NOT NULL,
    status           VARCHAR(12)  NOT NULL,
    response_status  INT          NULL,
    response_body    MEDIUMTEXT   NULL,
    created_at       DATETIME(6)  NOT NULL,
    expires_at       DATETIME(6)  NOT NULL,
    CONSTRAINT pk_idempotency_keys PRIMARY KEY (user_id, idem_key),
    CONSTRAINT fk_idempotency_keys_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_idempotency_keys_status CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    INDEX ix_idempotency_keys_expiry (expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- Security and money audit trail. Append-only; holds ids and masked values, never secrets.
CREATE TABLE audit_log (
    id               BIGINT        NOT NULL AUTO_INCREMENT,
    occurred_at      DATETIME(6)   NOT NULL,
    action           VARCHAR(48)   NOT NULL,
    outcome          VARCHAR(8)    NOT NULL,
    actor_user_id    VARCHAR(32)   NULL,
    subject_user_id  VARCHAR(32)   NULL,
    session_id       VARCHAR(32)   NULL,
    ip               VARCHAR(45)   NULL,
    user_agent       VARCHAR(255)  NULL,
    request_id       VARCHAR(36)   NULL,
    details          VARCHAR(1000) NULL,
    CONSTRAINT pk_audit_log PRIMARY KEY (id),
    CONSTRAINT ck_audit_log_outcome CHECK (outcome IN ('SUCCESS', 'FAILURE', 'DENIED')),
    INDEX ix_audit_log_subject (subject_user_id, occurred_at),
    INDEX ix_audit_log_actor (actor_user_id, occurred_at),
    INDEX ix_audit_log_action (action, occurred_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
