-- NexaBank schema, version 3: payee account numbers stop being stored in plain text.
--
-- Three steps, so that a failure part way through can simply be run again:
--   V3 (this file) adds the new columns, empty;
--   V4 (com.nexabank.payees.PayeeAccountBackfill, a Java migration, because it needs the field
--      keys) fills them from account_number;
--   V5 drops account_number and makes the new columns required.
--
-- account_enc     AES-256-GCM under the field keyring, bound to the payee's id.
-- account_hash    HMAC-SHA256 of the owner's id and the number: the "already saved" check.
-- account_masked  what the app shows, e.g. XXXXXXXXXX7734.
ALTER TABLE payees
    ADD COLUMN account_enc    VARCHAR(255) NULL AFTER account_number,
    ADD COLUMN account_hash   VARCHAR(64)  NULL AFTER account_enc,
    ADD COLUMN account_masked VARCHAR(20)  NULL AFTER account_hash;
