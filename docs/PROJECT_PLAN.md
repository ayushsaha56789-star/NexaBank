# NexaBank — Project Plan

A premium, next-generation digital banking **frontend** built with the latest Angular. It looks and behaves like a commercial fintech product (in the style of Revolut, Monzo and Fi), and has a Java Spring Boot + MySQL backend in `backend/`.

> **Two modes:** by default (and on the live site) the app runs on in-browser demo data: realistic fictional Indian banking data in INR, held in mock services and LocalStorage. `npm run start:backend` runs the same app against the Spring Boot API instead.

---

## 1. Summary

| Item | Detail |
|---|---|
| Product | NexaBank, a retail digital bank for India |
| Platform | Responsive web app for desktop, tablet and mobile |
| Framework | Angular 22.3 (latest stable), TypeScript 6 |
| Architecture | Standalone components, Signals, zoneless, OnPush by default, lazy-loaded routes |
| Styling | SCSS design tokens, CSS custom properties, glassmorphism, gradients |
| Icons | Lucide, rendered through our own `<nx-icon>` component |
| Charts | Hand-built SVG charts (area, bar, donut, sparkline, ring); no chart library |
| Persistence | Demo mode: LocalStorage (theme, language, onboarding progress, session, banking data). Http mode: MySQL through the backend; only preferences stay in LocalStorage |
| Backend | Spring Boot 4.2 REST API on Java 21 + MySQL with Flyway (`backend/`), plugged in behind the `BankingApi` abstraction |

**Demo login:** `aarav.sharma@example.com` / `Nexa@2026` · OTP `246810` · MPIN `1234` (the same in demo mode and on the dev backend)

---

## 2. Design system

The app is designed to look commercially made, not like a student project or an admin template.

- **Colour:** violet → indigo → blue brand gradient, a deep "ink" dark theme and a soft porcelain light theme. Every colour is a CSS variable (`src/styles/_tokens.scss`), so the two themes swap in one place.
- **Chart palette:** 6 categorical colours led by the brand violet. They pass the colour-blind-safety checks in both themes. Light mode has one contrast warning, so every chart also carries a legend or direct labels.
- **Typography:** *Manrope* for display numbers and headings, *Inter* for UI text, and tabular figures for every amount.
- **Surfaces:** layered cards with hairline borders, soft multi-layer shadows, frosted-glass top bar and popovers, and an ambient aurora background.
- **Motion:**
  - page view transitions and staggered section entrances
  - count-up balances and line-drawing charts
  - spring toggles, 3D card tilt with glare, and a circular theme reveal that spreads from the toggle
  - all motion respects `prefers-reduced-motion`
- **Components** (global classes): buttons (primary/secondary/outline/ghost/tint/danger), inputs, selects, range sliders, switches, checkboxes, segmented controls, tabs, chips, badges, callouts, numbered steps, skeleton loaders, empty states and tooltips.
- **Privacy mode:** one tap blurs every amount in the app, and the setting is remembered.

---

## 3. Architecture

```
src/
├─ styles/                 design tokens, base, global components
├─ app/
│  ├─ core/
│  │  ├─ api/              BankingApi (contract) + MockBankingApi (LocalStorage) + HttpBankingApi
│  │  ├─ data/             seed data, categories, bill providers, IFSC banks
│  │  ├─ models/           domain models / DTOs
│  │  ├─ services/         BankStore (signals), Auth, Theme, I18n, Onboarding, Toast, Storage, insights
│  │  └─ guards/           authGuard, guestGuard
│  ├─ shared/
│  │  ├─ ui/               icon, logo, money, modal, toasts, avatar, bank-card
│  │  ├─ charts/           area, bar, donut, sparkline, progress ring
│  │  ├─ pipes/            inr, mask, ago
│  │  └─ directives/       tooltip, click-outside
│  ├─ layout/              app shell: sidebar, top bar, mobile bottom nav, command palette, tour
│  └─ features/            one folder per page (lazy-loaded)
```

**Data flow:** Component → `BankStore` (signals + computed) → `BankingApi` → `MockBankingApi` in demo mode, `HttpBankingApi` → `/api/v1` on the backend in http mode.

Components never touch LocalStorage or HTTP directly. The mode comes from the build's environment file: `environment.backend.ts` (the `backend` configuration) sets `mode: 'http'`, and `app.config.ts` picks the implementation.

```
backend/                   Spring Boot 4.2, Java 21, package com.nexabank
├─ src/main/java/…         auth, transfers, payees, cards, bills, goals, deposits, notifications,
│                          profile, snapshot, admin, ledger, audit, security, seed, common, config
├─ src/main/resources/     application(-dev|-prod).yml, Flyway migrations V1 (schema), V2 (hardening), V3 + V5 (payee encryption)
├─ src/test/java/…         unit tests, and integration tests over HTTP against real MySQL (it/)
├─ db/                     create-database.sql, grant-app-privileges.sql
├─ API.md                  the HTTP contract the app uses
└─ README.md               running, configuration, security model, known limitations
```

---

## 4. Phases

Status: ✅ done · 🔄 in progress · ⏳ planned

### Phase 0 — Project foundation ✅
- Scaffold Angular 22 with SCSS, routing, strict TypeScript and zoneless change detection.
- Folder structure, component prefix `nx`, larger style budgets.
- Fonts, favicon, and a theme set before first paint so there is no flash of the wrong theme.

**Done when:** the app builds and the folder structure is in place.

### Phase 1 — Design system & core services ✅
- Design tokens (light and dark), base styles, keyframes, global components.
- Validated chart palette.
- Services:
  - `StorageService` with persisted signals
  - `ThemeService`: light / dark / system, with an animated switch
  - `I18nService`: English and हिन्दी, with a `t` pipe
  - `ToastService`
  - `AuthService`: mock login with an OTP step, and registration
  - `OnboardingService`: welcome flow, spotlight tour, checklist
  - `BankStore`: all banking state and derived figures
- Banking API contract plus a mock implementation with realistic latency.
- Seed data generator: 6 months of transactions (salary, rent, SIPs, Swiggy, Zepto, Uber, bills, and so on).

**Done when:** theme, language and onboarding progress survive a page reload.

### Phase 2 — Shared UI kit ✅
- `nx-icon`, `nx-logo`, `nx-money` (count-up, privacy blur, smaller paise), `nx-modal` (focus handling, Esc to close, bottom sheet on mobile), toasts, `nx-avatar`.
- `nx-bank-card`: realistic card with chip, network mark, 3D tilt, glare, flip to back, and frozen state.
- Charts: area/line with crosshair tooltip, grouped bars, donut, sparkline, progress ring.
- Pipes `inr` (Indian grouping, lakh/crore compact form), `mask`, `ago`; directives `nxTooltip`, `nxClickOutside`.

**Done when:** every component works in both themes and at every screen size.

### Phase 3 — Public screens ✅
- **Landing page:**
  - hero with a floating card stack and live-looking app preview
  - feature sections and a security section
  - testimonials, pricing tiers, FAQ and footer
- **Login:** email and password, show/hide password, "use demo account", OTP step with auto-advancing 6-box input, error states.
- **Register:** 4 steps (personal details → contact → OTP → password with a strength meter) with live validation and a success screen.
- Pricing tiers link to register with the plan pre-selected; "Try the live demo" signs in as the demo user in one click.
- Demo login: `aarav.sharma@example.com` / `Nexa@2026`, OTP `246810`.

**Done when:** a new user can register, log in and land on the dashboard.

### Phase 4 — App shell & navigation ✅
- Sidebar: grouped navigation, collapsible to an icon rail, promo card.
- Top bar: page title, search, notifications dropdown, theme toggle, language menu, profile menu.
- Mobile: bottom tab bar plus a "More" drawer.
- Command palette (Ctrl + K): search pages, transactions and help articles.
- Skeleton loading while data loads; route view transitions.

**Done when:** navigation works on desktop, tablet (icon rail) and mobile (bottom bar).

### Phase 5 — Dashboard ✅
- Greeting and a hero balance card (aurora gradient, count-up, privacy toggle, monthly change).
- Quick actions: send, UPI, scan QR, pay bills, add money, cards.
- Income / expense / savings stat tiles with sparklines.
- Cash-flow chart (3 or 6 months) and spending-by-category donut with legend.
- Recent transactions, upcoming bills, credit card summary, savings goals.
- Getting-started checklist and a Nexa AI insight card.

**Done when:** every widget is driven by the store and updates after a transfer or payment.

### Phase 6 — Money movement ✅
- **Accounts:** account switcher, details (account number shown on request, copy, IFSC tooltip), statements downloadable as CSV, full transaction list with search and filters, transaction detail and receipt, Fixed Deposit view.
- **Transfers:** guided 5-step flow (recipient → amount and mode → review → authenticate → success receipt), add-payee form with IFSC lookup, an IMPS/NEFT/RTGS explainer with limits and timings, and validation including insufficient-balance errors.
- **UPI:** UPI ID and QR, pay to UPI ID or contact, mock QR scanner, request money, UPI PIN pad, UPI Lite, recent UPI activity.
- **Bill payments:** category grid, saved billers with due/overdue status, fetch bill → pay flow, AutoPay toggles, add-biller flow, mobile recharge.

**Done when:** each flow changes balances, adds transactions and notifications, and shows a receipt.

**Deep links:**

| Page | Link | What it does |
|---|---|---|
| Accounts | `?account=<id>` | Selects that account |
| Accounts | `?txn=<id>` | Opens that transaction |
| Accounts | `?add=1` | Opens Add money |
| Transfers | `?payee=<id>&amount=<n>` | Pre-fills the transfer |
| UPI | `?to=<upiId>` | Starts a payment to that UPI ID |
| UPI | `?scan=1` | Opens the QR scanner |
| Bills | `?pay=<billerId>` | Starts paying that biller |
| Bills | `?add=<category>` | Opens Add biller for that category |
| Bills | `?recharge=1` | Opens mobile recharge |

Each page clears the link from the address bar once it has acted on it.

### Phase 7 — Cards & savings ✅
- **Cards:**
  - card carousel; reveal number and CVV after confirmation; flip
  - freeze / unfreeze; usage controls (online, international, contactless, ATM)
  - daily limit slider; credit usage ring; bill due date and reward points
  - block a lost card; pay the card bill
- **Savings & goals:** total saved, goal cards with progress rings, add money to a goal, create / edit / delete goals, round-up auto-save rules, FD calculator with sliders, and "Open FD".

**Done when:** card settings persist and goal contributions move real (mock) money.

**Deep links:**

| Page | Link | What it does |
|---|---|---|
| Cards | `?card=<id>` | Selects that card |
| Cards | `?freeze=1` | Starts freezing the selected card |
| Cards | `?pay=1` | Opens Pay card bill |
| Savings | `?fd=1` | Opens Open FD |
| Savings | `?new=1` | Opens New goal |
| Savings | `?goal=<id>` | Opens that goal |

**Saved in the browser only:** blocked-card status (`nexa:cards:blocked`) and the auto-save rules (`savings-rules`). With a real backend, both should become API fields.

### Phase 8 — Analytics & Nexa AI ✅
- **Analytics:** period switch; income vs expense bars; category donut; this month's spending pace against last month; top merchants; editable budgets per category with progress; written insights.
- **Nexa AI assistant:**
  - chat interface with suggestion chips and a typing indicator
  - streamed responses built from the user's real (mock) data: spending, bills, balances, tips, how-tos
  - responses include action buttons that open the relevant page

**Done when:** charts respond to period changes and the assistant answers at least 10 question types.

**Deep links:**

| Page | Link | What it does |
|---|---|---|
| Analytics | `?period=` | Selects a period: `this`, `last`, `3m` or `6m` |
| Analytics | `?category=<id>` | Focuses that category |
| Analytics | `?budget=<category>` | Opens that category's budget editor |
| Analytics | `?budget=new` | Opens the editor for a new budget |
| Nexa AI | `?q=<question>` | Asks that question straight away |
| Accounts (new) | `?q=<search>` | Shows the transaction list filtered by that search |
| Accounts (new) | `?category=<id>` | Shows the transaction list filtered by that category |

**Nexa AI:** a rule-based assistant in `features/assistant/nexa-engine.ts` that answers 28 kinds of question from the app's data. It runs in the browser and calls no AI service; with a backend, an LLM API could replace the engine.

**Fonts:** Inter and Manrope are now bundled with the app (`@fontsource-variable`), so the site makes no requests to Google Fonts or any other outside server.

### Phase 9 — Onboarding, Help Center & Settings ✅
- **First-time onboarding:** welcome flow (intro → theme → language → offer the tour), a spotlight product tour with 7 steps that resumes if interrupted, and an auto-completing getting-started checklist.
- **Help Center:**
  - searchable FAQs by category
  - step-by-step guides with numbered instructions
  - contact options (chat, call, email), a support-ticket form and a "report fraud" card
  - a button to restart the tour
- **Contextual help:** tooltips on banking terms (IFSC, IMPS, NEFT, RTGS, MPIN, CVV, and so on).
- **Settings / profile:** profile editing, appearance (theme cards), language, notification preferences, security (MPIN, 2FA, biometric, logged-in devices), privacy mode, reset onboarding, reset demo data.

**Done when:** a brand-new user is guided from login to their first transfer without outside help.

**Deep links:**

| Page | Link | What it does |
|---|---|---|
| Help Center | `?article=<id>` | Opens that article (old ids such as `fixed-deposits` still work) |
| Help Center | `?guide=<id>` | Opens a step-by-step guide |
| Help Center | `?q=<search>` | Searches the FAQs |
| Help Center | `?topic=<id>` | Filters FAQs by topic |
| Help Center | `?ticket=1&ref=<txn ref>` | Opens the support-ticket form, with the reference filled in |
| Settings | `?section=` | Opens `profile`, `appearance`, `language`, `notifications`, `security`, `privacy` or `data` |

**Help Center:** 15 FAQs across 6 topics, 8 guides, contact options, support tickets (saved in the browser under `nexa:help-tickets`), a report-fraud card with "Freeze my cards", and "Was this helpful?" votes.

**Settings:** profile editing with validation; theme, compact sidebar and language; notification switches, which now control which alerts appear; MPIN change, which cards, transfers and UPI then use; 2FA, biometric and signed-in devices; privacy mode and "Download my data"; tour, checklist and demo-data reset. Security and notification choices are kept in the browser (`settings:security`, `settings:notifications`) until the backend exists.

### Phase 10 — Quality, responsiveness & polish ✅
- Screenshot check of every page in light and dark at 1440, 1024, 768 and 390 px.
- Click-through check of every major button and interaction.
- Accessibility: focus rings, labels, keyboard navigation, reduced motion, contrast.
- Production build with no errors, within budget, and lazy chunks per feature.

**Done when:** a clean `ng build`, no console errors, and every page checked visually.

**Result:**
- **Sweep:** 15 pages × 2 themes × 4 widths = 120 screenshots. Each was audited for console errors, horizontal overflow, controls without a name and images without alt text. 0 issues.
- **Smoke test** in a fresh browser profile, all passing:
  - demo login with OTP;
  - a ₹500 transfer with MPIN, which then shows in account history with the new balance;
  - card freeze and unfreeze;
  - a visible focus ring on every Tab stop;
  - Ctrl+K and Escape;
  - logout, after which `/app` is guarded again.
- **Build:** initial bundle 396 kB raw / 106 kB transferred, every feature in its own lazy chunk, no budget warnings.
- **Fixes:**
  - Transfers overflowed at 390 px; the grid column is now `minmax(0, 1fr)`.
  - The placeholder 404 is replaced by a real page with path echo, dashboard or home, go back, and popular links.
  - `--text-3` raised to at least 4.5:1 contrast on every surface in both themes (WCAG AA).
  - Reset demo navigates through the router, so it is safe with any base href.
  - The FD minimum in help is now ₹10,000, matching the app.
  - Support copy now says plainly that it's a demo.
  - The PIN is called "MPIN" everywhere.
- **Known, harmless:** in `ng serve` only, Angular logs "Transition was skipped" when you navigate twice quickly. It is a dev-mode log; production builds don't show it.

### Phase 11 — Backend integration ✅
**Frontend: done.** Mock mode stays the default, so the live demo is unchanged. `npm run start:backend` runs the same app against the Spring Boot API.
- **Sign-in:**
  - Login and register go through the server's OTP challenge.
  - The access token is held in memory only. The refresh token is an HttpOnly cookie, so a reload brings the session back through `/auth/refresh`.
  - A 401 refreshes once and retries; if the refresh fails, the user is signed out.
  - The dev server sends the sign-in code in its reply for customer accounts, and the code screen offers it as a hint. Support and admin accounts never get it, so the hint is hidden for them instead of showing an old code.
- **MPIN:**
  - Checked on the server.
  - A correct MPIN returns a single-use step-up token for the action: payment, card reveal, card block, or a change that loosens card controls.
  - Screens with no PIN step of their own (bills, recharges, card bill) get a shared MPIN sheet. A wrong PIN shows the attempts left; a locked MPIN shows a clear message.
  - An account with no MPIN yet is asked to set one (account password, then the new PIN twice) and the payment carries on. "Forgot MPIN?" uses the same sheet, and it also clears a lock.
  - "Forgot MPIN?" is also on the PIN step of Transfers, Cards and UPI. Once the MPIN is locked it reads "Reset your MPIN", and after the reset the payment or card action carries on with the new PIN.
  - Changing the MPIN in Settings sends the current and new PIN together; the server checks both.
- **Settings → Security:**
  - The list of signed-in devices comes from the server. A device can be signed out, or all the others at once; signing out this device logs you out.
  - Change password (signs out your other devices).
- **Errors:**
  - Server error codes get clear messages. An expired sign-in or sign-up code goes back a step to send a new one, and "Resend" waits as long as the server says.
  - At sign-up, an email that already has an account is reported only after the right code, with a "Log in instead" link.
  - A payment the server is still processing is retried with the same key.
  - Add payee: if the server refuses (for example, more than 5 new payees in 24 hours), the sheet shows its message and stays open. Marking a payee as a favourite says so if it fails.
  - Bills and recharges show the server's message for its limits: ₹50,000 in total to payees and billers added in the last 24 hours, ₹5,000 for 24 hours after an MPIN reset, the daily limit, at most 5 new billers a day, and paying ahead of a bill up to the category's largest bill.
- **Notifications:** credit, debit and security alerts are written by the server along with the payment; the app just fetches them.
- **Wording in http mode:** text that only made sense for in-browser demo data now says where data is kept.
  - Settings → Privacy says accounts and payments are on NexaBank's servers, and preferences stay in this browser.
  - "Reset demo data" is hidden, and that section is called "Getting started".
  - The sign-up terms and the landing page FAQ say accounts are kept on NexaBank's demo server, so use made-up details.
- **Fix:** a sheet opened from another sheet (such as the MPIN prompt over a Pay sheet) now always shows on top.
- **Payments:** every call that moves money sends a fresh `Idempotency-Key`, so a retry can never charge twice.
- **Cards:** reveal (number and CVV come from the server), block, replace, pay the card bill, and redeem points.
  - Unfreezing a card, turning a control on (online, international, tap to pay, ATM) or raising the daily limit asks for the MPIN, so a stolen session can't open a card up. "Undo" after a freeze asks too. Freezing, turning a control off or lowering the limit needs no PIN. Closing the PIN sheet leaves the card as it was.
  - If a card change gets no clear answer (network or server error), the app reads the card back from the server instead of guessing, so the screen always matches the server.
- **Savings:**
  - Deleting a goal refunds its savings in one call.
  - The server sets the FD rate.
- **Profile:** in http mode, name, email and mobile are locked by KYC; address and city can be edited.
  - The server sends the mobile and PAN masked (e.g. "+91 ••••• •0000", "ABCXXXX34F"), and leaves out date of birth and PAN until KYC is done. Settings shows them as sent, or "Added when your KYC is complete". Only address and city are checked and saved, so a masked mobile no longer blocks saving.
  - Nexa AI's recharge answer mentions your number only when it has all 10 digits.
- **Fix:** after revealing card details, the next MPIN prompt on Cards (e.g. Block card) opened already filled and stuck. The pad is now cleared each time it opens.
- **Checks:** mock and backend builds are clean, and the smoke test passes 10/10 (it now also covers reveal, block → replace and card bill payment). A Settings check (change MPIN, a wrong current MPIN, the device list) passes in mock mode.
  - An http-mode check runs the backend build against a fake API in the browser. It passes 17/17: sign-in, a reload bringing the session back, an MPIN locked after 3 wrong tries, then reset (a wrong password first) with the transfer completing, "Forgot MPIN?" on Cards, the device list (phone icon for iOS, a device already gone just refreshes the list), change password, the http-mode wording, and no credit, debit or security notifications posted by the app.
  - Card controls in that check: freezing and turning tap to pay off need no PIN. Unfreezing, "Undo", turning international on and a higher daily limit ask for it. Closing the sheet puts the card back with no error. A PIN the server asks for that the app didn't expect (the card was frozen on another device) gets the same sheet. A refused payee shows the server's message.
  - A live pass ran the backend build against the real dev backend, on a scratch database. All of these work:
    - Sign-in with password and OTP, and a reload bringing the session back from the refresh cookie.
    - A ₹500 transfer to a saved payee with the MPIN, then the transfer in the account history and the server's debit alert in the bell.
    - Card details revealed with the MPIN, then freeze and unfreeze.
    - The masked mobile shown as sent, and an address saved and then put back.
    - The device list from the server, and logout.
  - It found no response that didn't fit the app. The only console line is Angular dev mode logging a skipped page transition; production builds don't log it.

**Backend: done.** Spring Boot 4.2 on Java 21 with MySQL and Flyway, package `com.nexabank`. The dev profile listens on 8081 (`PORT` overrides it; production defaults to 8080). The API contract is `backend/API.md`; running, configuration and the security model are in `backend/README.md`.
- **Schema:** Flyway V1 (schema, 18 tables) + V2 (security hardening, columns and checks only) + V3–V5 (payee account numbers encrypted: V3 adds the columns, V4 is a Java migration that encrypts existing payees in one transaction, V5 drops the plain column) + V6 (a Java migration that re-encrypts card numbers and PANs bound to their row) + V7 (`rate_buckets` and `unknown_login_failures`, so the per-account rate limits and the unknown-email lockout are shared by every instance), 20 tables in all.
- **API:** 50 routes under `/api/v1` in 17 modules: auth, transfers, payees, cards, bills, goals, deposits, notifications, profile, snapshot and admin, plus ledger, audit, security, seed, common and config behind them.
- **Sign-in:** Argon2id passwords, then a 6-digit email code. A 15-minute access token is checked against the live session on every request. The refresh token is an HttpOnly cookie, rotated on every use, and reusing an old one ends the session.
- **MPIN:** Argon2id, locked for an hour after 3 wrong tries. Payments, card reveal, card block and loosening card controls each need a single-use step-up token (120 s) tied to its purpose.
- **Money:** exact decimals checked on the server, row locks, append-only ledger entries, and `Idempotency-Key` so a retry never pays twice.
- **Limits on money out:** ₹1 crore a day across transfers and bills. Payees and billers added in the last 24 hours can receive ₹50,000 between them, and at most 5 of each can be added per day. For 24 hours after an MPIN reset, only ₹5,000 can go out. Own-card payments, goals and deposits don't count.
- **Staff:** SUPPORT and ADMIN roles with masked data only; locking, unlocking and signing a customer out each need the staff member's password and a reason; and an audit log the API's database user can't change. Search matches an email or phone number only as a whole (any common phone format), names by part of the full name and ids exactly; the search term is never written to the audit log.
- **Encryption at rest:** card numbers, PAN and payee account numbers use AES-256-GCM. Each value is bound to its row (the AES-GCM associated data holds the column and row id), so a value copied onto another customer's row no longer decrypts there. Payee numbers also have a keyed hash per customer to catch duplicates and a masked copy for display; their plain-text column is gone.
- **Security review:** findings fixed. That covered the outbound daily and new-recipient limits, the cooling period after an MPIN reset, and the step-up for loosening card controls. It also closed the encoded-path rate-limit bypass, tied the refresh grace period to the same browser, removed staff codes from responses, and made startup checks strict by default. Afterwards payee account numbers were encrypted, card numbers and PANs bound to their row, and staff search made exact. Then the rate limits that protect an account (per email, and per user for MPIN and password checks) and both sign-in lockouts moved into the database, so every instance shares them, and signing a customer out came to need the staff password too. The rest are listed under Known limitations in `backend/README.md`.
- **Tests:** 285 (148 unit, 137 integration over HTTP against real MySQL), all passing. The smoke scripts for sign-in, staff and money pass against the dev server.
- **Not deployed:** the hosted site stays on the mock API. Hosting the backend needs a Java host, a MySQL database, an email service for codes and production keys (see `backend/README.md`). Upgrading an existing database: back up first and stop every older copy of the API; after V7, run `db/grant-app-privileges.sql` again so `nexa_app` can use the two new tables. The README's upgrade notes also cover recovering from a failed V4 or V6.

---

## 5. Pages & routes

| Route | Page | Guard |
|---|---|---|
| `/` | Landing | — |
| `/login`, `/register` | Authentication | guest |
| `/app/dashboard` | Dashboard | auth |
| `/app/accounts` | Accounts & statements | auth |
| `/app/transfers` | Guided money transfer | auth |
| `/app/upi` | UPI payments | auth |
| `/app/bills` | Bill payments & recharges | auth |
| `/app/cards` | Cards & controls | auth |
| `/app/savings` | Savings goals & FDs | auth |
| `/app/analytics` | Spending analytics | auth |
| `/app/assistant` | Nexa AI assistant | auth |
| `/app/help` | Help Center | auth |
| `/app/settings` | Profile & settings | auth |
| `**` | 404 | — |

---

## 6. Backend integration plan (Spring Boot + MySQL)

### 6.1 Swap-in strategy
1. ✅ `core/api/http-banking.api.ts`: `HttpBankingApi extends BankingApi`, one method per endpoint below. A 4xx body `{ "message": "…" }` is shown to the user as-is; network and 5xx errors get a friendly message.
2. ✅ `core/api/api.config.ts`: set `DEFAULT_API_CONFIG.mode` to `'http'` (and `baseUrl`) to switch. `app.config.ts` picks the implementation; no component changes.
3. ✅ `core/api/auth.interceptor.ts`: adds `Authorization: Bearer <token>` from memory (`AuthTokens`) and sends cookies only on `/auth/*` calls. On a 401 it refreshes once and retries; if that fails it signs out.
4. ✅ `AuthService` calls `/api/v1/auth/*` (login → OTP, register → OTP, refresh and logout with `X-Requested-With: NexaBank`). It verifies the MPIN with `POST /me/mpin/verify` and keeps the step-up token for the next guarded call.
5. ✅ `proxy.conf.json` forwards `/api` to `http://localhost:8081`, the backend dev port. `ng serve --configuration backend` (`npm run start:backend`) uses it together with `environment.backend.ts`.
6. ✅ The Spring Boot service itself, in `backend/` (see Phase 11).

### 6.2 REST endpoints
The table below is the original proposal; the frontend now also calls the routes listed after it. The final contract is `backend/API.md`.

| Method | Endpoint | Maps to |
|---|---|---|
| POST | `/api/v1/auth/login` → `/auth/otp/verify` | `verifyCredentials`, `completeLogin` |
| POST | `/api/v1/auth/register` | `register` |
| GET | `/api/v1/me/snapshot` | `getSnapshot` |
| GET | `/api/v1/accounts/{id}/transactions?from&to&page` | transaction list |
| POST | `/api/v1/transfers` | `transfer` |
| POST | `/api/v1/accounts/{id}/add-money` | `addMoney` |
| POST | `/api/v1/payees` / PUT `/{id}` | `savePayee` |
| POST | `/api/v1/bills/{billerId}/pay` | `payBill` |
| POST/PUT | `/api/v1/billers` | `saveBiller` |
| PATCH | `/api/v1/cards/{id}` | `updateCard` |
| CRUD | `/api/v1/goals`, POST `/goals/{id}/fund` | goals |
| POST | `/api/v1/deposits` | `openFixedDeposit` |
| PUT | `/api/v1/me/profile`, `/me/budgets` | profile, budgets |
| POST | `/api/v1/notifications` | `addNotification` |
| PATCH | `/api/v1/notifications/read` `{ ids }` | `markNotificationsRead` |

**Added in Phase 11:**

| Method | Endpoint | Maps to | MPIN step-up |
|---|---|---|---|
| POST | `/api/v1/auth/register/otp` → `/verify` → `/register` | `register` | — |
| POST | `/api/v1/auth/refresh`, `/auth/logout` | session restore, logout | — |
| POST | `/api/v1/me/mpin/verify` `{ mpin, purpose }` | step-up token (120 s, single use) | — |
| PUT | `/api/v1/me/mpin` | change MPIN | — |
| POST | `/api/v1/me/mpin` `{ password, newMpin }` | set a first MPIN, or reset a forgotten or locked one | — |
| GET | `/api/v1/me` | whether an MPIN is set | — |
| PUT | `/api/v1/me/password` | change password (signs out other devices) | — |
| GET, DELETE | `/api/v1/me/sessions`, `/me/sessions/{id}` | signed-in devices, sign one out | — |
| POST | `/api/v1/me/sessions/revoke-others` | sign out everywhere else | — |
| POST | `/api/v1/cards/{id}/reveal` | `revealCard` | CARD_REVEAL |
| POST | `/api/v1/cards/{id}/block` `{ reason }` | `blockCard` | CARD_BLOCK |
| POST | `/api/v1/cards/{id}/replace` | `replaceCard` | — |
| POST | `/api/v1/cards/{id}/pay` `{ amount, fromAccountId }` | `payCard` | PAYMENT |
| POST | `/api/v1/cards/{id}/redeem` | `redeemCard` | — |
| PATCH | `/api/v1/cards/{id}` that loosens the card (unfreeze, a control turned on, a higher daily limit) | `updateCard` | CARD_CONTROLS |
| DELETE | `/api/v1/goals/{id}?refundTo=` | `deleteGoal` | — |
| GET | `/api/v1/notifications` | `getNotifications` | — |

Transfers and bill payments also need a PAYMENT step-up token. Every call that moves money sends `Idempotency-Key`.

### 6.3 MySQL tables
Flyway `V1__schema.sql` creates 18 tables: `users`, `user_roles`, `customer_profiles`, `sessions`, `refresh_tokens`, `otp_challenges`, `step_up_tokens`, `accounts`, `transactions`, `payees`, `upi_contacts`, `cards`, `billers`, `savings_goals`, `notifications`, `budgets`, `idempotency_keys`, `audit_log`. `V2__security_hardening.sql` adds columns and checks only. V3–V5 replace the plain payee account number with an encrypted one, a keyed hash and a masked copy. V6 binds card numbers and PANs to their row. V7 adds `rate_buckets` and `unknown_login_failures`, which hold the shared rate limits and the lockout for unknown emails, for 20 tables in all.

Card controls are columns on `cards`; fixed deposits are accounts; bill payments are ledger entries in `transactions`. Theme, language and onboarding state stay in the browser.

Money columns are `DECIMAL(15,2)`. Every money move runs in one transaction, locks the customer's rows and writes append-only ledger entries.

---

## 7. How to run

```bash
npm install
npm start          # http://localhost:4200
npm run build      # production build → dist/nexabank/browser
npm run start:backend   # same app against the Spring Boot API on :8081 (via proxy.conf.json)
```

**Backend:** needs JDK 21 and MySQL 8.4 or later. From `backend/`, set `NEXA_DB_URL`, `NEXA_DB_USER` and `NEXA_DB_PASSWORD` and run `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev` (port 8081). `./mvnw test` runs the tests; point `NEXA_TEST_MYSQL_URL` at a throwaway MySQL server for the integration tests. Details are in `backend/README.md`.

**Deploy on Render:** `render.yaml` defines a static site, so the live site runs in demo mode. In the Render dashboard choose New → Blueprint, pick this repo and Apply. Render runs `npm ci && npm run build` on Node 24, publishes `dist/nexabank/browser`, and rewrites every route to `index.html`. Each push to `main` redeploys. **Live:** https://nexabank-9qhs.onrender.com

## 8. Assumptions
- All people, account numbers, IFSC codes and references are fictional. Merchant names appear only to make the data look realistic.
- A newly registered user sees the demo dataset under their own name, so every screen has data to show.
- Translations cover navigation, the dashboard and common actions in English and Hindi. Longer content stays in English for now.
