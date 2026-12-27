-- NexaBank: data rights for the runtime user, table by table. Run as a MySQL administrator
-- AFTER the first start has let Flyway create the tables (table grants need the tables), and
-- again after any migration that adds a table:
--
--   mysql -u root -p nexabank < backend/db/grant-app-privileges.sql
--
-- Least privilege: the API gets only what its code does to each table. In particular
--   * audit_log is INSERT and SELECT only, so the running API (or anyone who takes it over)
--     can't rewrite or erase the audit trail;
--   * transactions and user_roles are never updated or deleted: the ledger is append-only and
--     staff roles change only by a DBA, by hand;
--   * no DDL anywhere: schema changes go through Flyway as nexa_migrator.
-- If a later feature needs a new right, add it here deliberately rather than granting ALL.

REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'nexa_app'@'%';

-- Identity and sign-in
GRANT SELECT, INSERT, UPDATE         ON nexabank.users             TO 'nexa_app'@'%';
GRANT SELECT, INSERT                 ON nexabank.user_roles        TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE         ON nexabank.customer_profiles TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE         ON nexabank.sessions          TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON nexabank.refresh_tokens    TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON nexabank.otp_challenges    TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON nexabank.step_up_tokens    TO 'nexa_app'@'%';

-- Rate limits and unknown-email sign-in lockouts, shared by every API instance (V7)
GRANT SELECT, INSERT, UPDATE, DELETE ON nexabank.rate_buckets           TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON nexabank.unknown_login_failures TO 'nexa_app'@'%';

-- Money
GRANT SELECT, INSERT, UPDATE         ON nexabank.accounts          TO 'nexa_app'@'%';
GRANT SELECT, INSERT                 ON nexabank.transactions      TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE         ON nexabank.payees            TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE         ON nexabank.upi_contacts      TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE         ON nexabank.cards             TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE         ON nexabank.billers           TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON nexabank.savings_goals     TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON nexabank.idempotency_keys  TO 'nexa_app'@'%';

-- Everything else
GRANT SELECT, INSERT, UPDATE, DELETE ON nexabank.notifications     TO 'nexa_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON nexabank.budgets           TO 'nexa_app'@'%';

-- Append-only audit trail
GRANT SELECT, INSERT                 ON nexabank.audit_log         TO 'nexa_app'@'%';

FLUSH PRIVILEGES;
