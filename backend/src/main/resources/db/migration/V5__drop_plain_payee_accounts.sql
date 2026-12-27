-- NexaBank schema, version 5: the plain-text payee account number goes.
--
-- V4 filled account_enc, account_hash and account_masked for every payee; the NOT NULLs below
-- fail if it missed one, before anything is dropped. One statement, so it applies whole or not
-- at all. The new unique key is added with the old one dropped: fk_payees_user needs an index
-- that starts with user_id, and either one is it.
ALTER TABLE payees
    MODIFY COLUMN account_enc    VARCHAR(255) NOT NULL,
    MODIFY COLUMN account_hash   VARCHAR(64)  NOT NULL,
    MODIFY COLUMN account_masked VARCHAR(20)  NOT NULL,
    ADD CONSTRAINT uq_payees_account_hash UNIQUE (user_id, account_hash, ifsc),
    DROP INDEX uq_payees_account,
    DROP COLUMN account_number;
