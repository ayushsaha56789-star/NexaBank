# NexaBank API

The backend for the NexaBank web app: Spring Boot 4.2, Java 21, MySQL 8.4 or later (tested on 9.1),
schema managed by Flyway. The HTTP contract the Angular app uses is in [API.md](API.md).

- [Run it locally](#run-it-locally)
- [Run it in production](#run-it-in-production)
- [Database setup](#database-setup)
- [Staff accounts](#staff-accounts)
- [Configuration reference](#configuration-reference)
- [Tests](#tests)
- [Security model](#security-model)
- [Known limitations](#known-limitations)

## Run it locally

You need JDK 21 and a MySQL server you can create a database on.

```sh
cd backend
NEXA_DB_URL="jdbc:mysql://localhost:3306/nexabank?sslMode=PREFERRED&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true" \
NEXA_DB_USER=<user> NEXA_DB_PASSWORD=<password> \
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

The `dev` profile:

- listens on **8081**, which is where the Angular dev proxy (`proxy.conf.json`) sends `/api`;
- uses the DEV-ONLY keys from `application-dev.yml`, which the server refuses to start with
  under any other profile;
- writes one-time codes to the log instead of emailing them, and returns customers' codes in
  the API response as `devOtp`;
- creates a demo customer, **aarav.sharma@example.com / Nexa@2026**, OTP **246810**,
  MPIN **1234**. Every new registration gets its own copy of the demo data;
- allows `http://localhost:4200` and `http://127.0.0.1:4200` as app origins, and sends the
  refresh cookie without `Secure` so it works over plain http.

Then start the app from the repository root with `npm run start:backend`, which serves it on
4200 in http mode and forwards `/api` to 8081. Plain `npm start` uses the in-browser mock API.

To also get an administrator, set `NEXA_ADMIN_EMAIL` and `NEXA_ADMIN_PASSWORD` before the first
start (see [Staff accounts](#staff-accounts)).

## Run it in production

Build the jar and run it with the `prod` profile:

```sh
./mvnw -DskipTests package
java -jar target/nexabank-api-1.0.0.jar --spring.profiles.active=prod
```

**Production rules apply under `prod` and under any profile set that doesn't include `dev` or
`test`, including no profile at all.** If a rule fails, the server won't start, and the error
lists each problem. The rules (`config/StartupSecurityCheck.java`):

- Each key is set, is base64 of at least 32 random bytes, is not a DEV-ONLY or TEST-ONLY key,
  and differs from every other key.
- Cookies are `Secure`.
- `NEXA_APP_ORIGINS` is set, and every origin in it is https.
- OTP codes aren't logged, and they're sent by email.
- Demo mode is off. The one exception is a public sandbox with no real customers, which sets
  `NEXA_DEMO_ENABLED=true` and `NEXA_DEMO_ALLOW_IN_PRODUCTION=true`. In a sandbox, customers'
  codes come back in the API response, but staff codes never do.

The API expects to sit behind a TLS-terminating reverse proxy that serves the Angular app from
the same origin (so CORS stays off). See [Behind a proxy](#behind-a-proxy) for the client IP.

### Generating keys

Each key is base64 of 32 random bytes:

```sh
openssl rand -base64 32
```

Generate a separate key for each of `NEXA_JWT_SECRET`, `NEXA_HMAC_KEY` and `NEXA_CVV_KEY`, and
one more for each field-encryption key. `NEXA_FIELD_KEYS` is a keyring in the form
`v1:<base64>,v2:<base64>`, and `NEXA_FIELD_KEY_ACTIVE` names the key that new data is written
with. To rotate it, add `v2`, make it active, and keep `v1` in the ring for as long as any data
encrypted with it remains.

Keep these keys in a secret store. Changing `NEXA_HMAC_KEY` invalidates every MPIN, OTP and
token hash. Changing `NEXA_CVV_KEY` changes every card's CVV. Losing a field key makes the data
encrypted with it unreadable.

### Behind a proxy

Rate limits, lockouts and the audit log record the client IP. Behind a reverse proxy, the
`prod` profile sets `NEXA_FORWARD_HEADERS=native`, so Tomcat takes the IP from
`X-Forwarded-For`. By default Tomcat trusts that header from any private-range address (10/8,
172.16/12, 192.168/16, 127/8). If other machines share those ranges, list only your proxies:

```sh
SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES='10\.0\.4\.(10|11)'
```

The value is a regular expression matched against the proxy's IP. If clients reach the API
directly, with no proxy, set `NEXA_FORWARD_HEADERS=none`, or any client can choose the IP that
is recorded for it.

## Database setup

The API uses two MySQL users, so a bug in the running API can't change the schema or rewrite
the ledger and audit log:

| User | Used by | Rights |
|---|---|---|
| `nexa_migrator` | Flyway, at startup (`NEXA_DB_MIGRATION_USER` / `_PASSWORD`) | DDL and data on `nexabank.*` |
| `nexa_app` | the running API (`NEXA_DB_USER` / `_PASSWORD`) | per-table data rights only; `audit_log` and `transactions` are insert-only |

1. Replace the two `CHANGE_ME` passwords in `db/create-database.sql`. Then, as a MySQL
   administrator, run:
   ```sh
   mysql -u root -p < db/create-database.sql
   ```
   If the database is on another host, uncomment the `REQUIRE SSL` lines and use
   `sslMode=VERIFY_IDENTITY` in `NEXA_DB_URL`.
2. Start the API once. Flyway connects as `nexa_migrator` and creates the tables. The API then
   stops with "Access denied for user nexa_app", which is expected at this point, because
   `nexa_app` has no rights yet.
3. Grant the runtime rights, then start the API again:
   ```sh
   mysql -u root -p nexabank < db/grant-app-privileges.sql
   ```

Run step 3 again after any migration that adds a table, such as V7. Migrations that only
change existing tables or their data, such as V2 to V6, don't need it. The server's time zone
doesn't matter: the URL pins the session to UTC, and every timestamp is stored in UTC.

Migrations are never edited once they have been applied. Hibernate only validates the schema
(`ddl-auto: validate`), so an entity that doesn't match the tables stops the server at startup.

**Upgrading an existing database.** Back up the database first, and stop every running copy
of the API before the new one starts: an older version writes values the new one refuses.

- **From V2:** V3 to V5 take payee account numbers out of plain text. V4
  (`PayeeAccountBackfill`, a Java migration, since it needs the field keys) encrypts each saved
  number with the active field key, then V5 drops the plain column. After V5 the numbers can
  only be read with the field keys.
- **From V5:** V6 (`PanBindingMigration`, also Java) binds every stored card number and PAN to
  its row. It decrypts each one and encrypts it again under the active key, with the row's id
  in the associated data, which also moves it off any retired key. Every key that ever wrote a
  card number or PAN must still be in `NEXA_FIELD_KEYS`.
- **From V6:** V7 adds `rate_buckets` and `unknown_login_failures`, which hold the per-account
  rate limits and the lockout of unknown emails for every instance. Run
  `db/grant-app-privileges.sql` again after it: until `nexa_app` has rights on the two tables,
  sign-in, registration, staff search and every MPIN or password check fail.

**If V4 or V6 fails.** Each runs in one transaction, so none of its writes are kept. Flyway
still records the failed version in `flyway_schema_history`, though, because MySQL can't roll
back schema changes, and every start then stops with "Detected failed migration to version 6"
(or 4). The first error names the table and row id that failed, never the value. Fix the cause,
which is usually a retired key missing from `NEXA_FIELD_KEYS` (if the value itself is damaged,
restore that row from the backup). Then, as `nexa_migrator`, delete the record and start the
API again:

```sql
DELETE FROM flyway_schema_history WHERE version = '6' AND success = 0;
```

## Staff accounts

There are three roles, and the server reads them from `user_roles` on every request. A token
never carries roles.

| Role | May use |
|---|---|
| `CUSTOMER` | their own data under `/api/v1/**` |
| `SUPPORT` | the read-only staff tools under `/api/v1/admin/**`: customer search with masked data, and signing a customer out (with a reason and the staff member's password) |
| `ADMIN` | everything `SUPPORT` can, plus locking and unlocking customers and reading the audit log |

**The first administrator.** Set these before a start:

- `NEXA_ADMIN_EMAIL`
- `NEXA_ADMIN_PASSWORD` (the password policy applies)
- optionally `NEXA_ADMIN_FIRST_NAME`, `NEXA_ADMIN_LAST_NAME` and `NEXA_ADMIN_PHONE`

If no account with that email exists, the server creates an `ADMIN` with it. If the email
already belongs to a customer, the server logs a warning and leaves that account as it is; it
never promotes an existing account. After the first sign-in, remove `NEXA_ADMIN_PASSWORD` from
the environment.

**Other staff.** The API has no endpoint that grants roles, and `nexa_app` can't delete roles.
A DBA makes the change by hand: the person registers, and then the DBA runs, as an administrator
user:

```sql
-- Replace the account's roles with SUPPORT.
DELETE FROM nexabank.user_roles WHERE user_id = (SELECT id FROM nexabank.users WHERE email = 'name@yourbank.example');
INSERT INTO nexabank.user_roles (user_id, role)
SELECT id, 'SUPPORT' FROM nexabank.users WHERE email = 'name@yourbank.example';
```

The change takes effect on the next request. Use a separate account for staff work, not
someone's own customer account. Staff sign in the same way as customers (password and an
emailed code), and their codes are never returned in a response, even in dev or a sandbox.

## Configuration reference

All settings are in `src/main/resources/application.yml`, and the profile files override them.
Spring's relaxed binding means any `nexa.*` setting can be set from the environment, for
example `nexa.limits.daily-outbound` becomes `NEXA_LIMITS_DAILY_OUTBOUND`.

| Variable | Default | Purpose |
|---|---|---|
| `PORT` | 8080 (dev: 8081) | HTTP port |
| `NEXA_DB_URL` | localhost:3306/nexabank | JDBC URL; keep `connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true` |
| `NEXA_DB_USER`, `NEXA_DB_PASSWORD` | `nexa_app`, empty | runtime database user |
| `NEXA_DB_MIGRATION_USER`, `NEXA_DB_MIGRATION_PASSWORD` | the runtime user | Flyway's user |
| `NEXA_DB_POOL_SIZE` | 20 | connection pool size |
| `NEXA_JWT_SECRET` | none | HS256 key for access tokens |
| `NEXA_HMAC_KEY` | none | HMAC key for OTPs, MPIN lookups and token hashes |
| `NEXA_CVV_KEY` | none | derives card CVVs |
| `NEXA_FIELD_KEYS`, `NEXA_FIELD_KEY_ACTIVE` | none, `v1` | AES-GCM keyring for PAN and card numbers |
| `NEXA_APP_ORIGINS` | none (dev: localhost:4200) | allowed browser origins, comma separated |
| `NEXA_CORS_ENABLED` | false | turn on only if the app is served from another origin |
| `NEXA_OTP_DELIVERY` | `email` (dev: `log`) | how one-time codes are sent |
| `NEXA_OTP_MAIL_FROM` | none | sender address for code emails |
| `NEXA_SMTP_HOST`, `NEXA_SMTP_PORT`, `NEXA_SMTP_USER`, `NEXA_SMTP_PASSWORD` | none, 587 | SMTP server; use STARTTLS |
| `NEXA_FORWARD_HEADERS` | `none` (prod: `native`) | see [Behind a proxy](#behind-a-proxy) |
| `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` | private ranges | which proxy IPs to trust |
| `NEXA_ADMIN_EMAIL`, `NEXA_ADMIN_PASSWORD`, `NEXA_ADMIN_FIRST_NAME`, `NEXA_ADMIN_LAST_NAME`, `NEXA_ADMIN_PHONE` | none | first administrator; see [Staff accounts](#staff-accounts) |
| `NEXA_DEMO_ENABLED`, `NEXA_DEMO_ALLOW_IN_PRODUCTION` | false | public sandbox only |

The money limits (`nexa.limits.*`), lockouts, OTP rules and rate limits are documented in
API.md under Limits. `daily-outbound` must not be set below `rtgs-max`, or a full-size RTGS
transfer becomes impossible.

## Tests

```sh
./mvnw test
```

The unit tests need nothing. The integration tests (`src/test/java/com/nexabank/it`) run the
whole application over HTTP against a real MySQL server. Point them at one:

```sh
NEXA_TEST_MYSQL_URL="jdbc:mysql://127.0.0.1:3307/?sslMode=DISABLED" \
NEXA_TEST_MYSQL_USER=root NEXA_TEST_MYSQL_PASSWORD= \
./mvnw test
```

Each run creates a database `nexabank_it_<random>`, applies the migrations to it and drops it
at the end. Set `NEXA_TEST_KEEP_DB=1` to keep the database for inspection. The test user needs
the rights to create and drop databases, so use a throwaway server, never one with real data.
Without these variables the tests start a `mysql:8.4` container if Docker is running, and skip
the integration tests otherwise (`TestDatabase.java`).

Run a single class with `-Dtest=AuthIntegrationTest`.

## Security model

In short (API.md has the details each client must follow):

- **Passwords:** Argon2id (19 MiB, 2 iterations). The policy needs 8 to 128 characters and
  rejects common passwords and ones containing the user's name or email. Five failed sign-ins
  lock the account for 15 minutes. An email with no account locks the same way, so the answers
  don't tell anyone which emails are customers.
- **Sign-in:** password first, then a 6-digit code by email. A code lasts 5 minutes and allows
  5 attempts. Codes are stored only as HMACs.
- **Sessions:**
  - **Access token:** a 15-minute HS256 JWT. It is checked against the live session on every
    request, so signing out, revoking a session or locking an account takes effect at once.
  - **Refresh token:** an opaque token in the `nexa_rt` cookie (`HttpOnly`, `Secure`,
    `SameSite=Strict`, path `/api/v1/auth`), rotated on every use.
  - **Reuse of a refresh token** ends the whole session. For 20 seconds after a rotation the old
    token still works, but only from the same browser (two tabs refreshing at once).
  - **Timeouts and the session cap:** a session ends after 30 minutes idle or 12 hours in all.
    A user has at most 10 sessions; a new one revokes the oldest.
- **MPIN:** 4 digits, Argon2id, three failures lock it for an hour. Payments, revealing a
  card, blocking a card and loosening card controls each need a single-use step-up token that
  lasts 120 seconds and is tied to its purpose. Resetting the MPIN with the password holds
  payments out of the bank to ₹5,000 for 24 hours.
- **Authorization:** roles come from the database on every request. Every customer query is
  scoped to the signed-in user, so another user's id gets a 404, not their data. Staff see
  masked data only.
- **Money:**
  - **Integrity:** amounts are exact decimals in paise, checked at the server. Every money move
    locks the customer's rows and writes an append-only ledger entry. An `Idempotency-Key` header
    makes a retried request return the original result instead of paying twice.
  - **Outbound limits:** at most ₹1 crore leaves the bank per day across transfers and bills.
    Payees and billers added in the last 24 hours can receive ₹50,000 between them, and a
    customer can add at most 5 of each per day.
- **Requests:**
  - **Cross-site protection:** on every `/auth` request, a browser's `Origin` must be one of
    `NEXA_APP_ORIGINS`, and `Sec-Fetch-Site: cross-site` is refused. Refresh and sign-out, the
    two endpoints that use the cookie, also need `X-Requested-With: NexaBank`.
  - **Request handling:** request bodies are capped at 16 KB, and error bodies never include
    stack traces or internal messages.
  - **Rate limits:** sign-in and registration per email, MPIN and password checks per user,
    and staff searches per staff member, are kept in the database, so every instance shares
    them. The email or user id is stored only as an HMAC. The traffic limits per IP and per
    user are kept in each instance's memory; see [Known limitations](#known-limitations).
- **Data at rest:** PAN, card numbers and payee account numbers are encrypted with AES-256-GCM
  under a rotatable keyring. Each value is bound to its row: the associated data holds the
  column and row id, so a value copied onto another customer's row doesn't decrypt there, and
  the read fails instead. A payee's duplicate check uses a keyed hash per customer. CVVs are
  derived, never stored. Passwords, MPINs, codes and tokens are stored only as hashes.
- **Audit:** every sign-in, security change, money move and staff action is written to
  `audit_log`, which the API's database user can't change or delete.

## Known limitations

These came out of the security review and were left open on purpose. Fix them before they
matter for your deployment.

1. **Traffic limits are per instance.**
   - **What:** the limits that `RateLimitFilter` applies to every request (per IP on `/auth`,
     per signed-in user, per IP without a token) are kept in each instance's memory. A
     database write on every request would cost more than it protects. The limits that
     protect an account, and both lockouts, are shared through the database.
   - **Effect:** with N instances, a client gets up to N times the traffic allowance.
   - **To fix:** before running more than one instance, enforce these limits at the gateway.
2. **Lockout as denial of service.** Anyone who knows a customer's email can keep their account
   locked by failing sign-ins every 15 minutes. That is the price of a lockout. Watch for it in
   the audit log (`AUTH_LOGIN_LOCKED`) and rate-limit by IP at the edge.
3. **`nexa_app` can insert into `user_roles`.** Registration and the admin bootstrap need this
   right. If the running API were fully taken over, it could grant itself a role. Watch the
   table, or move registration's role insert behind a database procedure.
4. **No step-up on adding a payee or biller.** Adding one needs only a signed-in session. Money
   to a new payee or biller is held by the new-recipient limit instead, and every payment still
   needs the MPIN.
