-- NexaBank schema, version 2: security hardening.

-- When the MPIN was last reset with the password. A reset proves only the password, so for a
-- while after one, payments out of the bank are held to a small total
-- (nexa.limits.mpin-reset-window / mpin-reset-total). Setting a first MPIN or changing it with
-- the current one doesn't set this.
ALTER TABLE users ADD COLUMN mpin_reset_at DATETIME(6) NULL AFTER mpin_locked_until;

-- The SHA-256 of the user agent that replaced a refresh token. Inside the short grace window
-- after a refresh, the replaced token still works for the same browser (two tabs refreshing at
-- once); from any other user agent it is treated as theft and ends the session, as it would
-- after the window.
ALTER TABLE refresh_tokens ADD COLUMN rotated_ua_hash VARCHAR(64) NULL AFTER rotated_at;

-- CARD_CONTROLS: the MPIN confirmation for a card change that loosens it (unfreeze, switching a
-- channel on, a higher daily limit).
ALTER TABLE step_up_tokens
    DROP CHECK ck_step_up_tokens_purpose,
    ADD CONSTRAINT ck_step_up_tokens_purpose
        CHECK (purpose IN ('PAYMENT', 'CARD_REVEAL', 'CARD_BLOCK', 'CARD_CONTROLS'));
