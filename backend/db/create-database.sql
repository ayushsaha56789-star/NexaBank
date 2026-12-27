-- NexaBank: create the database and its two users. Run once, as a MySQL administrator:
--
--   mysql -u root -p < backend/db/create-database.sql
--
-- Replace both CHANGE_ME passwords before running (or ALTER USER afterwards). Use long random
-- values, e.g. `openssl rand -base64 24`, and keep them in your secret store, not in this file.
--
-- Two users, so a bug in the running API can't change the schema:
--   nexa_migrator  owns the schema; used only by Flyway (NEXA_DB_MIGRATION_USER/_PASSWORD).
--   nexa_app       the runtime user (NEXA_DB_USER/_PASSWORD); data rights only, granted by
--                  grant-app-privileges.sql once Flyway has created the tables.
--
-- Use '%' only behind a private network; otherwise pin the host to the API servers' address.

CREATE DATABASE IF NOT EXISTS nexabank
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'nexa_migrator'@'%' IDENTIFIED BY 'CHANGE_ME_migrator_password';
CREATE USER IF NOT EXISTS 'nexa_app'@'%' IDENTIFIED BY 'CHANGE_ME_app_password';

-- Require TLS for both users when the database is not on the same host as the API.
-- ALTER USER 'nexa_migrator'@'%' REQUIRE SSL;
-- ALTER USER 'nexa_app'@'%' REQUIRE SSL;

-- Flyway needs DDL rights on this schema only.
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE
    ON nexabank.* TO 'nexa_migrator'@'%';

FLUSH PRIVILEGES;
