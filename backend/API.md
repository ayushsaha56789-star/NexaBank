# NexaBank API v1

The contract between the NexaBank Angular app and the Spring Boot backend. Everything is JSON
over HTTPS under `/api/v1`. To run, configure and test the server, see [README.md](README.md).

- [Conventions](#conventions)
- [Signing in](#signing-in)
- [Account security (`/me`)](#account-security-me)
- [Step-up: MPIN before sensitive actions](#step-up-mpin-before-sensitive-actions)
- [Money moves and idempotency](#money-moves-and-idempotency)
- [Customer endpoints](#customer-endpoints)
- [Staff endpoints (`/admin`)](#staff-endpoints-admin)
- [Errors](#errors)
- [Limits](#limits)

## Conventions

| | |
|---|---|
| Base path | `/api/v1`. In development the API listens on `http://localhost:8081` (`PORT` overrides it), and the Angular dev server proxies `/api` to it. |
| Auth | `Authorization: Bearer <accessToken>`. The token is read from this header only, never from the query string, a form field or a cookie. |
| Ids | Opaque strings with a type prefix: `usr_`, `acc_`, `txn_`, `pay_`, `crd_`, `bil_`, `gol_`, `ntf_`, `ses_`, `chl_`, `upc_`. Don't parse them. |
| Money | JSON numbers or numeric strings with at most 2 decimal places, in rupees: `250`, `250.5`, `"250.50"`. Responses always use 2 decimals. Zero, negative, `NaN`, more than 2 decimals and exponents that leave fractions (`"1e-3"`) are refused with `400 VALIDATION_FAILED`. |
| Dates | Instants are ISO-8601 UTC (`2026-12-27T09:30:00Z`); calendar dates are `YYYY-MM-DD`. "Today", for daily limits, is the Indian calendar day (Asia/Kolkata). |
| Request ids | Every response carries `X-Request-Id` (a fresh UUID). A client-supplied one is ignored. Quote it when reporting a problem; staff can find the request in the audit log by it. |
| Bodies | At most 16 KB (`413 PAYLOAD_TOO_LARGE`). `Content-Type: application/json` on every request with a body. |
| Roles | `CUSTOMER`, `SUPPORT`, `ADMIN`. Customer routes need `CUSTOMER`; `/admin/**` needs `SUPPORT` or `ADMIN`. Roles are read from the database on every request, so a role change takes effect at once. |
| Other people's data | Every customer object is checked against the signed-in customer. Another customer's id gets the same `404 NOT_FOUND` as an id that doesn't exist, so ids can't be probed. |
| Masking | A customer sees their own account numbers in full. A card's full number and CVV come only from `POST /cards/{id}/reveal`. Everything else is masked: the PAN (`ABCXXXX34F`), the mobile number in the profile, payees' account numbers (last four digits), the email an OTP was sent to, and every email, phone and account number staff see. |

## Signing in

Signing in is a password followed by a 6-digit one-time code sent by email. A refresh token keeps
the user signed in. It lives in an `HttpOnly`, `Secure`, `SameSite=Strict` cookie named `nexa_rt`
that is sent only to `/api/v1/auth`, so page scripts can't read it.

### Cross-site protection on `/auth`

- Every `/auth` POST from a browser must come from one of the app's origins (`NEXA_APP_ORIGINS`). A
  request with `Sec-Fetch-Site: cross-site`, or with a foreign `Origin`, gets
  `403 CSRF_CHECK_FAILED`.
- `refresh` and `logout`, which use the cookie, also need the header `X-Requested-With: NexaBank`.
  Send them with `withCredentials: true`.

### Endpoints

| Method and path | Body | Success |
|---|---|---|
| `POST /auth/login` | `{email, password}` | `200` challenge: `{challengeId, destination, expiresIn, resendIn, devOtp?}` |
| `POST /auth/otp/verify` | `{challengeId, otp}` | `200` signed in (below) + `Set-Cookie: nexa_rt` |
| `POST /auth/otp/resend` | `{challengeId}` | `200` challenge |
| `POST /auth/register/otp` | `{firstName, lastName, email, phone}` | `200` challenge |
| `POST /auth/register/verify` | `{challengeId, otp}` | `204` |
| `POST /auth/register` | `{challengeId, password}` | `200` signed in + cookie; `user.isNew: true` |
| `POST /auth/refresh` | none (cookie) | `200` signed in + a **new** cookie |
| `POST /auth/logout` | none (cookie) | `204`; the session and its tokens are revoked and the cookie is cleared |

A signed-in response looks like this:

```json
{
  "accessToken": "eyJ...",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "user": { "id": "usr_...", "name": "Aarav Sharma", "email": "aarav@example.com",
            "roles": ["CUSTOMER"], "isNew": false }
}
```

### Rules

- **Wrong email or password:** both give the same `400 BAD_CREDENTIALS`, so the response doesn't
  show whether an email has an account.
- **Login lockout:** 5 failures lock sign-in for 15 minutes (`423 ACCOUNT_LOCKED`, with
  `Retry-After`). Wrong one-time codes count as failures too.
- **Disabled accounts:** a user that staff have locked gets `403 ACCOUNT_DISABLED`.
- **One-time codes** are valid for 5 minutes and 5 attempts. Each wrong code returns
  `422 OTP_INVALID` with `attemptsLeft`; after that, or after expiry, the code gives
  `400 OTP_EXPIRED`.
- **Resending:** wait `resendIn` seconds between sends (`429 RESEND_TOO_SOON`). There are at most 4
  sends per challenge and 10 per email address per 15 minutes (`429 OTP_SEND_LIMIT`).
- **`devOtp`** appears only in development and in a public sandbox, and never for a staff
  (`SUPPORT` or `ADMIN`) sign-in: a staff code goes to their mailbox only. Outside the `dev` and
  `test` profiles the server refuses to start with demo codes on, unless it is explicitly marked
  as a public sandbox (see README).
- **Registering:** the three registration steps must finish within 15 minutes. An email that
  already has an account gets `409 EMAIL_TAKEN`, but only after its code is verified, so the
  registration form can't be used to look up who banks here. Registration always creates a
  `CUSTOMER`. Staff roles come only from the admin bootstrap or a DBA (see README).
- **Passwords:** 8–128 characters, with at least two of upper case, lower case, digits and
  symbols. A common password is refused even with digits or symbols added (`Password@123`), and
  so is a password containing the user's name or the start of their email
  (`400 VALIDATION_FAILED`).
- **Access tokens** last 15 minutes. Refresh before they expire, or on a `401`.
- **Refresh tokens** rotate on every use. If a refresh token is used again after it was replaced,
  that is taken as theft: the whole session is revoked (`401 SESSION_EXPIRED`). The exception is a
  retry within 20 seconds **from the same browser** (same `User-Agent`), such as two tabs
  refreshing at once: it gets an access token and no new cookie. From another browser, even inside
  the 20 seconds, it revokes the session, so a thief who refreshes first is caught when the real
  browser refreshes.
- **Sessions** end after 30 minutes without activity, or 12 hours after sign-in, whichever comes
  first. A customer has at most 10 sessions; signing in again ends the oldest.
- **Ended sessions:** a revoked or expired session gets `401 SESSION_EXPIRED` on every request,
  even while its access token hasn't expired yet.

## Account security (`/me`)

These routes need only a signed-in user (any role), except `/me/mpin*`, which needs `CUSTOMER`.

| Method and path | Body | Success |
|---|---|---|
| `GET /me` | | `{id, name, email, roles, mpinSet}` |
| `PUT /me/password` | `{currentPassword, newPassword}` | `204`; every **other** session is signed out |
| `GET /me/sessions` | | `[{id, device, ip, createdAt, lastSeenAt, current}]` |
| `DELETE /me/sessions/{id}` | | `204` |
| `POST /me/sessions/revoke-others` | | `204` |
| `POST /me/mpin` | `{password, newMpin}` | `204`; sets the MPIN, or resets a forgotten or locked one with the password. A reset starts a 24-hour cooling period (below). |
| `PUT /me/mpin` | `{currentMpin, newMpin}` | `204` |
| `POST /me/mpin/verify` | `{mpin, purpose}` | `{stepUpToken, expiresIn}` (see below) |

An MPIN is 4 digits. Repeated digits (`1111`) and runs (`1234`, `4321`) are refused.

**MPIN reset cooling:** resetting an existing MPIN proves only the password. For 24 hours after a
reset, payments out of NexaBank (transfers of every mode, and bill payments except to the
customer's own NexaBank card) can total ₹5,000; more gets `422 MPIN_RESET_LIMIT`. Setting a first
MPIN, or changing it with `PUT /me/mpin`, doesn't start it, and changing it doesn't end it. The
customer gets a security alert saying so.

## Step-up: MPIN before sensitive actions

Paying, revealing a card's number, blocking a card, and loosening a card's controls each need
the MPIN entered just before the action:

1. `POST /me/mpin/verify` with `{mpin, purpose}`, where `purpose` is `PAYMENT`, `CARD_REVEAL`,
   `CARD_BLOCK` or `CARD_CONTROLS`. The response is `{stepUpToken, expiresIn: 120}`.
2. Send the action with the header `X-Step-Up-Token: <stepUpToken>`.

How the token works:

- It is valid for 120 seconds and for **one** action.
- It is bound to the user, the session and the purpose. A `CARD_REVEAL` token can't pay, and a
  token from another session doesn't work.
- It is used up even if the action then fails (for example `INSUFFICIENT_FUNDS`). Ask for a new
  one before retrying.

Errors:

- A missing, expired, used or mismatched token gets `403 STEP_UP_REQUIRED`.
- A wrong MPIN gets `422 MPIN_INVALID` with `attemptsLeft`.
- After 3 wrong MPINs, the MPIN is locked for 1 hour (`423 MPIN_LOCKED`, with `Retry-After`). The
  user can reset it right away with their password (`POST /me/mpin`).
- With no MPIN set, the response is `422 MPIN_NOT_SET`.

## Money moves and idempotency

Every request that moves money needs an `Idempotency-Key` header: 8–64 characters of
`A-Z a-z 0-9 _ -`. Use a fresh random key (a UUID) for each payment the user starts, and the
**same** key when retrying it after a timeout or network error.

- **Same key, same body:** the first answer is returned again, byte for byte, with the header
  `Idempotent-Replayed: true`. No money moves a second time, and no new step-up token is needed.
- **Same key, different body or route:** `422 IDEMPOTENCY_KEY_REUSED`.
- **Same key while the first request is still running:** `409 REQUEST_IN_PROGRESS`. Retry shortly.
- **No key:** `400 IDEMPOTENCY_KEY_REQUIRED`. A malformed key gets `400 IDEMPOTENCY_KEY_INVALID`.
- **Scope:** keys belong to one customer, and are kept for 24 hours.
- **Failed attempts:** a request that failed validation or a business rule leaves nothing behind.
  Fixing it and sending it with the same key works.

Money moves lock the accounts involved, so parallel requests can't overdraw an account or pass a
daily limit twice.

## Customer endpoints

All of these need the `CUSTOMER` role.

### Overview

| Method and path | Notes |
|---|---|
| `GET /me/snapshot` | Everything the app shows at start-up, in one consistent read: `{profile, accounts, transactions, payees, cards, billers, goals, upiContacts, notifications, budgets}`. `transactions` covers the last 12 months. |
| `GET /me/profile` | `{id, customerId, firstName, lastName, email, phone, dob, pan, address, city, upiId, kycStatus, memberSince, tier}`. `dob` and `pan` may be null; `pan` is masked. |
| `PUT /me/profile` | `{address, city}`. Only the address can be changed here; name, contact details and KYC data can't. |
| `GET /me/budgets`, `PUT /me/budgets` | `{"food": 8000, "travel": 5000, ...}`; the `PUT` replaces the whole set. |
| `GET /accounts` | The customer's accounts, including fixed deposits. |

### Transfers

`POST /transfers` needs the `Idempotency-Key` and `X-Step-Up-Token` (`PAYMENT`) headers.

```json
{ "fromAccountId": "acc_...", "amount": 2500, "mode": "IMPS", "note": "Rent", "payeeId": "pay_..." }
{ "fromAccountId": "acc_...", "amount": 250, "mode": "UPI", "upiId": "riya@okaxis", "payeeName": "Riya" }
```

- `mode` is `UPI`, `IMPS`, `NEFT` or `RTGS`. The bank modes need `payeeId`; UPI needs `upiId` and
  `payeeName`.
- The response is `{transaction, account}`, where `account` is the debited account after the
  payment.
- Errors:
  - `422 INSUFFICIENT_FUNDS`
  - `422 LIMIT_EXCEEDED`: over the per-transaction limit for the mode
  - `422 DAILY_LIMIT`: UPI's daily total, or the ₹1 crore a day that can leave NexaBank in all
  - `422 NEW_PAYEE_LIMIT`: payees and billers added in the last 24 hours can receive ₹50,000
    between them, not each
  - `422 MPIN_RESET_LIMIT`: within 24 hours of an MPIN reset (see above)
  - `422 ACCOUNT_NOT_ELIGIBLE`: for example, paying from a fixed deposit
  - `422 ACCOUNT_CLOSED`
- The messages of the limit errors say how much is left, for example "₹20,000 left".

`POST /accounts/{id}/add-money` takes `{amount, source}` and the `Idempotency-Key` header. It is a
demo feature: outside demo mode it returns `403 ADD_MONEY_UNAVAILABLE`.

### Payees

| Method and path | Body |
|---|---|
| `GET /payees` | |
| `POST /payees` → `201` | `{name, bank, accountNumber, ifsc, upiId?, nickname?, favourite?}`. A duplicate gives `409 PAYEE_EXISTS`. More than 100 payees, or more than 5 added in 24 hours, give `422 PAYEE_LIMIT`. |
| `PUT /payees/{id}` | `{nickname, favourite}`. Bank details can't be edited. Add a new payee instead; the new-payee limit then applies to it. |

### Cards

| Method and path | Headers | Body or response |
|---|---|---|
| `PATCH /cards/{id}` | Step-up `CARD_CONTROLS` when the change loosens the card | `{frozen?, controls?: {online?, international?, contactless?, atm?}, dailyLimit?}`. Fields left out stay as they are. Unfreezing, switching a control on, or raising the daily limit needs the step-up token (`403 STEP_UP_REQUIRED` without it). Without the token nothing changes, not even the tightening parts of a mixed change. The token is checked after validation and the blocked-card check, so a `400`, `404` or `422 CARD_BLOCKED` doesn't spend it. Freezing, switching off, lowering, or a change that changes nothing needs none and doesn't spend a token sent with it. |
| `POST /cards/{id}/reveal` | Step-up `CARD_REVEAL` | `{number, cvv, expiry}`. The only route that returns them; the response has `Cache-Control: no-store`. |
| `POST /cards/{id}/block` | Step-up `CARD_BLOCK` | `{reason}`: one of `Lost`, `Stolen`, `Damaged`, `Suspicious activity`. Blocking is permanent. |
| `POST /cards/{id}/replace` | | Issues a new card for a blocked one (`422 CARD_NOT_BLOCKED` otherwise). |
| `POST /cards/{id}/pay` | Idempotency + step-up `PAYMENT` | `{amount, fromAccountId}`: pays a credit card's bill. Returns `{transaction, account, card, biller}`. Rejected with `422 CARD_AMOUNT` if over the outstanding amount. |
| `POST /cards/{id}/redeem` | Idempotency | Turns reward points into credit (`422 NOT_ENOUGH_POINTS`). Returns `{card, value, points, biller}`. |

A blocked card gets `422 CARD_BLOCKED` for any change.

### Billers and bills

| Method and path | Headers | Body |
|---|---|---|
| `POST /billers` → `201` | | `{category, provider, consumerNumber, nickname?, autopay?}`. A duplicate gives `409 BILLER_EXISTS`; too many give `422 TOO_MANY_BILLERS`. More than 5 added in 24 hours give `422 BILLER_LIMIT`; the customer's own NexaBank credit card doesn't count. |
| `PUT /billers/{id}` | | `{nickname, autopay}` |
| `POST /bills/{id}/pay` | Idempotency + step-up `PAYMENT` | `{amount, fromAccountId}`. Returns `{transaction, account, biller, card}`. See the amount rules below. |

Bill amounts (`422 BILL_AMOUNT` otherwise):

- `credit-card`, `fastag` and `mobile` take any amount up to ₹2,00,000.
- Any other bill with something due is paid in full: `amount` must equal `amountDue`.
- A bill with nothing due can be paid early, up to the largest bill of its category (for
  example ₹4,200 for electricity or ₹1,400 for gas). The error message names that maximum:
  "Nothing is due on this bill. You can pay up to ₹X in advance."

A bill payment counts against the same outbound limits as a transfer (`NEW_PAYEE_LIMIT` for a
biller added in the last 24 hours, `MPIN_RESET_LIMIT`, `DAILY_LIMIT`), except a payment to the
customer's own NexaBank credit card, which stays in the bank. `POST /cards/{id}/pay` never
counts against them.

### Savings goals

| Method and path | Headers | Body |
|---|---|---|
| `POST /goals` → `201` | | `{name, icon, target, targetDate, theme, monthly}`. The server keeps `saved` and ignores a client-sent value. Too many give `422 TOO_MANY_GOALS`. |
| `PUT /goals/{id}` | | Same body |
| `POST /goals/{id}/fund` | Idempotency | `{amount, fromAccountId}`. Returns `{transaction, account, goal}`; over the target gives `422 GOAL_AMOUNT`. |
| `DELETE /goals/{id}?refundTo=acc_...` | Idempotency | Closes the goal and returns what was saved to `refundTo`. Returns `{refund}`. |

### Fixed deposits

`POST /deposits` takes `{amount, months, fromAccountId}` and the `Idempotency-Key` header.

- `amount` is at least ₹10,000; `months` is 6–60.
- Success is `201` with `{transaction, account, deposit}`.

### Notifications

| Method and path | Body |
|---|---|
| `GET /notifications` | Newest first |
| `POST /notifications` → `201` | `{kind, title, body, link?}` |
| `PATCH /notifications/read` → `204` | `{ids: [...]}`. Ids that aren't the customer's are ignored. |

## Staff endpoints (`/admin`)

These routes need the `SUPPORT` or `ADMIN` role. Staff accounts don't have customer access:
customer routes return `403`, and customers get `403` here. Every action is audited.

| Method and path | Who | Notes |
|---|---|---|
| `GET /admin/users?q=&limit=` | Both | `q` is 3–100 characters. A whole email address or mobile number (in any form registration accepts) finds the user who has exactly that one; part of one finds nobody. Anything else is matched against the full name (contains; `%` and `_` match literally) or the id (exact). `limit` is 1–50. Limited to 30 searches a minute. Returns `[{id, name, email, phone, roles, status, createdAt, lastLoginAt}]`; email and phone are masked. SUPPORT sees customers only. |
| `GET /admin/users/{id}` | Both | Status, lockouts, KYC, sessions and accounts (masked). SUPPORT gets `404` for a staff member and doesn't see session IPs. |
| `POST /admin/users/{id}/lock` | ADMIN | `{reason, password}`: `reason` is up to 200 characters, `password` is the admin's own. Signs the user out everywhere and stops them signing in (`ACCOUNT_DISABLED`). A closed (`DISABLED`) account gets `409 USER_DISABLED`. |
| `POST /admin/users/{id}/unlock` | ADMIN | `{reason, password}`. Sets the user back to active and clears any sign-in or MPIN lockout. |
| `POST /admin/users/{id}/sessions/revoke` | Both | `{reason, password}`, as for lock: `password` is the staff member's own. Signs the user out everywhere. Returns `{revoked}`. |
| `GET /admin/audit?userId=&action=&before=&limit=` | ADMIN | Newest first, up to 100 per page; pass `nextBefore` as `before` for the next page. Returns `{events: [{id, occurredAt, action, outcome, actorUserId, subjectUserId, sessionId, ip, requestId, details}], nextBefore}`. |

Some actions are refused whatever the role:

- Staff acting on their own account get `422 OWN_ACCOUNT`.
- Locking or unlocking an ADMIN gets `403 TARGET_IS_ADMIN`. An administrator's account is changed
  by operations in the database, not by a peer.
- A wrong password on lock, unlock or revoke gets `422 PASSWORD_INVALID`, and counts toward the
  staff member's own sign-in lockout.

## Errors

Every error has one shape, whatever the status:

```json
{ "code": "INSUFFICIENT_FUNDS", "message": "There isn't enough money in this account.",
  "requestId": "6f1c...", "fields": { "amount": "..." }, "attemptsLeft": 2 }
```

`code` is stable; branch on it. `message` is safe to show to the user. `fields` (on
`VALIDATION_FAILED`) and `attemptsLeft` appear only where they apply. Error bodies never contain
stack traces, exception names or SQL.

| Status | Codes |
|---|---|
| 400 | `VALIDATION_FAILED`, `MALFORMED_REQUEST`, `MISSING_HEADER`, `BAD_REQUEST`, `INVALID_REQUEST`, `BAD_CREDENTIALS`, `OTP_EXPIRED`, `IDEMPOTENCY_KEY_REQUIRED`, `IDEMPOTENCY_KEY_INVALID` |
| 401 | `UNAUTHENTICATED` (no or bad token), `SESSION_EXPIRED` (sign in again) |
| 403 | `FORBIDDEN` (wrong role), `STEP_UP_REQUIRED`, `CSRF_CHECK_FAILED`, `ACCOUNT_DISABLED`, `TARGET_IS_ADMIN`, `ADD_MONEY_UNAVAILABLE` |
| 404 | `NOT_FOUND`: also for other customers' objects |
| 405, 406, 415 | `METHOD_NOT_ALLOWED`, `NOT_ACCEPTABLE`, `UNSUPPORTED_MEDIA_TYPE` |
| 409 | `EMAIL_TAKEN`, `PAYEE_EXISTS`, `BILLER_EXISTS`, `USER_DISABLED`, `REQUEST_IN_PROGRESS`, `CONCURRENT_UPDATE`, `CONFLICT` |
| 413 | `PAYLOAD_TOO_LARGE` |
| 422 | Business rules: `INSUFFICIENT_FUNDS`, `LIMIT_EXCEEDED`, `DAILY_LIMIT`, `NEW_PAYEE_LIMIT`, `BALANCE_LIMIT`, `ACCOUNT_LIMIT`, `ACCOUNT_NOT_ELIGIBLE`, `ACCOUNT_CLOSED`, `BILL_AMOUNT`, `CARD_AMOUNT`, `CARD_BLOCKED`, `CARD_NOT_BLOCKED`, `NOT_ENOUGH_POINTS`, `GOAL_AMOUNT`, `TOO_MANY_GOALS`, `TOO_MANY_BILLERS`, `PAYEE_LIMIT`, `BILLER_LIMIT`, `MPIN_RESET_LIMIT`, `OTP_INVALID`, `MPIN_INVALID`, `MPIN_NOT_SET`, `PASSWORD_INVALID`, `IDEMPOTENCY_KEY_REUSED`, `OWN_ACCOUNT` |
| 423 | `ACCOUNT_LOCKED`, `MPIN_LOCKED` (with `Retry-After`) |
| 429 | `RATE_LIMITED`, `RESEND_TOO_SOON`, `OTP_SEND_LIMIT` (with `Retry-After`) |
| 500 | `INTERNAL`: logged with the request id; nothing else is returned |
| 503 | `BUSY` (password hashing is at capacity, retry), `OTP_DELIVERY_FAILED` |

## Limits

| What | Limit |
|---|---|
| IMPS | ₹5,00,000 per transfer |
| NEFT | ₹1,00,00,000 per transfer |
| RTGS | ₹2,00,000 to ₹1,00,00,000 |
| UPI | ₹1,00,000 per transfer and ₹1,00,000 per day |
| Bill payment | ₹2,00,000 per payment |
| Payees and billers added in the last 24 hours | ₹50,000 in total between them |
| Everything leaving NexaBank (transfers and bill payments) | ₹1,00,00,000 a day (IST) |
| After an MPIN reset with the password | ₹5,000 in total for 24 hours |
| Adding payees; adding billers | 5 each in 24 hours |
| Add money (demo) | ₹2,00,000 per payment, ₹5,00,000 per day |
| `/auth` requests | 30 a minute per IP; registration 10 a minute per IP; login 10 a minute per email |
| Requests without a token (other than health) | 120 a minute per IP |
| Signed-in requests | 300 a minute per user; MPIN checks 10 a minute per user |

Payments that stay in the bank (to the customer's own NexaBank card, a goal or a deposit) don't
count against the outbound limits. The limits are configurable (`nexa.limits.*`); the values
above are the defaults.

Rate limits apply to the path as the server routes it, so percent-encoding a segment
(`/api/v1/%61uth/login`) doesn't move a request out of its limit. The limits per email and the
MPIN and password checks per user are counted in the database, so they hold across every server
process. The ones per IP, and the 300 a minute per user, are counted in each process: with more
than one instance, enforce those at the gateway as well (see README).

### Health

`GET /actuator/health`, `/actuator/health/liveness` and `/actuator/health/readiness` return
`{"status":"UP"}`, with no details. Health covers the database but not email, so an SMTP outage
doesn't take instances out of the load balancer. No other actuator endpoint is exposed.
