import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, firstValueFrom } from 'rxjs';
import { API_CONFIG } from '../api/api.config';
import { AuthTokens, StepUpPurpose } from '../api/auth-tokens';
import { BankingError } from '../api/banking.api';
import { toBankingError } from '../api/http-banking.api';
import { MpinSetup } from './mpin-setup.service';
import { StorageService } from './storage.service';

export interface Session {
  name: string;
  email: string;
  loggedInAt: string;
  /** True for an account created via the register flow. */
  isNew?: boolean;
}

export interface RegisteredUser {
  firstName: string;
  lastName: string;
  email: string;
  phone: string;
  password: string;
}

/** Result of an MPIN check. `attemptsLeft` comes from the server in http mode. */
export interface PinCheck {
  ok: boolean;
  attemptsLeft?: number;
}

/** An OTP that was sent (backend/API.md: POST /auth/login, /auth/otp/resend, /auth/register/otp). */
interface Challenge {
  challengeId: string;
  destination?: string;
  expiresIn?: number;
  resendIn?: number;
  devOtp?: string;
}

/** A signed-in browser or app (GET /me/sessions), newest first. */
export interface AuthSession {
  id: string;
  /** A label such as "Chrome on Windows". */
  device: string;
  ip: string;
  createdAt: string;
  lastSeenAt: string;
  current: boolean;
}

/** What the backend returns once a user is authenticated. */
interface AuthResponse {
  accessToken: string;
  tokenType: 'Bearer';
  expiresIn: number;
  user: { id: string; name: string; email: string; roles: string[]; isNew?: boolean };
}

export const DEMO_CREDENTIALS = { email: 'aarav.sharma@example.com', password: 'Nexa@2026', otp: '246810', pin: '1234' };

/** CSRF guard the API requires on cookie-authenticated calls (refresh, logout). */
const CSRF = new HttpHeaders({ 'X-Requested-With': 'NexaBank' });

/**
 * Sign-in, sign-up and MPIN checks.
 *
 * - `mock` mode (default, the Render demo): checked in the browser against DEMO_CREDENTIALS
 *   and LocalStorage, exactly as before.
 * - `http` mode: the Spring Boot API checks everything (backend/API.md). OTPs go through a
 *   `challengeId`. The access token lives in memory ({@link AuthTokens}), and the refresh token is
 *   an HttpOnly cookie, so on load {@link restore} calls /auth/refresh to bring the session back.
 *   MPIN checks return a single-use step-up token that the guarded call sends.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly storage = inject(StorageService);
  private readonly router = inject(Router);
  private readonly http = inject(HttpClient);
  private readonly tokens = inject(AuthTokens);
  private readonly api = inject(API_CONFIG);
  /** Talking to the Spring Boot API (http mode) rather than the in-browser mock. */
  readonly remote = this.api.mode === 'http';
  private readonly mpinSetup = inject(MpinSetup);

  /** In http mode the session is rebuilt from /auth/refresh, so nothing about it is stored. */
  readonly session = this.remote ? signal<Session | null>(null) : this.storage.persisted<Session | null>('session', null);
  readonly isLoggedIn = computed(() => this.session() !== null);

  /** The code to show in the "demo, use code …" hint. Null when the server sends a real one. */
  readonly devOtp = signal<string | null>(this.remote ? null : DEMO_CREDENTIALS.otp);

  /**
   * Does this account have an MPIN? Http mode reads it from GET /me after sign-in (null until
   * then). A new customer outside the demo has none until they set one. Mock mode: always.
   */
  readonly mpinSet = signal<boolean | null>(this.remote ? null : true);

  private challengeId: string | null = null;
  private refreshing: Promise<boolean> | null = null;

  // ── Login ──

  /** Step 1: check the credentials. Resolves once an OTP has been sent. */
  async verifyCredentials(email: string, password: string): Promise<void> {
    if (this.remote) {
      this.challenge(await this.post<Challenge>('/auth/login', { email: email.trim(), password }));
      return;
    }
    await delay(900);
    const users = this.storage.get<RegisteredUser[]>('users', []);
    const known =
      (email.trim().toLowerCase() === DEMO_CREDENTIALS.email && password === DEMO_CREDENTIALS.password) ||
      users.some((u) => u.email.toLowerCase() === email.trim().toLowerCase() && u.password === password);
    if (!known) throw new Error('The email or password you entered is incorrect.');
  }

  /** Step 2: verify the OTP and open the session. */
  async completeLogin(email: string, otp: string): Promise<void> {
    if (this.remote) {
      this.open(await this.post<AuthResponse>('/auth/otp/verify', { challengeId: this.challengeId, otp }));
      return;
    }
    await delay(700);
    if (otp !== DEMO_CREDENTIALS.otp) throw new Error('That code doesn’t match. Please try again.');
    const user = this.storage.get<RegisteredUser[]>('users', []).find((u) => u.email.toLowerCase() === email.toLowerCase());
    this.session.set({
      name: user ? `${user.firstName} ${user.lastName}` : 'Aarav Sharma',
      email: user?.email ?? DEMO_CREDENTIALS.email,
      loggedInAt: new Date().toISOString(),
    });
  }

  /** Send a fresh OTP for the current login or sign-up. */
  async resendOtp(): Promise<void> {
    if (this.remote) this.challenge(await this.post<Challenge>('/auth/otp/resend', { challengeId: this.challengeId }));
  }

  /** One-click demo sign-in (landing page): both steps with the demo account. */
  async demoLogin(): Promise<void> {
    if (this.remote) {
      await this.verifyCredentials(DEMO_CREDENTIALS.email, DEMO_CREDENTIALS.password);
      await this.completeLogin(DEMO_CREDENTIALS.email, this.devOtp() ?? DEMO_CREDENTIALS.otp);
      return;
    }
    await this.completeLogin(DEMO_CREDENTIALS.email, DEMO_CREDENTIALS.otp);
  }

  // ── Sign-up: details → OTP → password ──

  /** Sign-up step 1: send an OTP to the phone. Http mode always sends one, even for a taken email. */
  async startRegistration(details: Omit<RegisteredUser, 'password'>): Promise<void> {
    if (this.remote) {
      this.challenge(await this.post<Challenge>('/auth/register/otp', details));
      return;
    }
    await delay(800);
  }

  /**
   * Sign-up step 2: check the OTP. Http mode answers 409 EMAIL_TAKEN here, after the right code,
   * so only the owner of the mailbox learns that the email already has an account.
   */
  async verifyRegistration(otp: string): Promise<void> {
    if (this.remote) {
      await this.post('/auth/register/verify', { challengeId: this.challengeId, otp });
      return;
    }
    await delay(700);
    if (otp !== DEMO_CREDENTIALS.otp) throw new Error('That code doesn’t match. Please try again.');
  }

  /** Sign-up step 3: set the password and open the session. Http mode takes name/email/phone from the challenge. */
  async register(user: RegisteredUser): Promise<void> {
    if (this.remote) {
      this.open(await this.post<AuthResponse>('/auth/register', { challengeId: this.challengeId, password: user.password }), true);
      return;
    }
    await delay(1100);
    const users = this.storage.get<RegisteredUser[]>('users', []);
    if (users.some((u) => u.email.toLowerCase() === user.email.toLowerCase()) || user.email.toLowerCase() === DEMO_CREDENTIALS.email) {
      throw new Error('An account with this email already exists.');
    }
    this.storage.set('users', [...users, user]);
    this.session.set({
      name: `${user.firstName} ${user.lastName}`,
      email: user.email,
      loggedInAt: new Date().toISOString(),
      isNew: true,
    });
  }

  /**
   * Stops duplicate sign-ups early in mock mode. In http mode the server decides, and only
   * once the OTP is right: /auth/register/verify answers 409 EMAIL_TAKEN, shown on the code step.
   */
  emailExists(email: string): boolean {
    if (this.remote) return false;
    const e = email.trim().toLowerCase();
    return e === DEMO_CREDENTIALS.email || this.storage.get<RegisteredUser[]>('users', []).some((u) => u.email.toLowerCase() === e);
  }

  // ── Session lifecycle (http mode) ──

  /** App start: bring back a session from the refresh cookie. No-op in mock mode. */
  async restore(): Promise<void> {
    if (this.remote) await this.refresh();
  }

  /**
   * Get a new access token from the refresh cookie. Concurrent callers share one request
   * (the server treats a reused refresh token as theft). Resolves false if the session is gone.
   */
  refresh(): Promise<boolean> {
    if (!this.remote) return Promise.resolve(this.isLoggedIn());
    this.refreshing ??= firstValueFrom(this.http.post<AuthResponse>(this.api.baseUrl + '/auth/refresh', {}, { headers: CSRF, withCredentials: true }))
      .then((res) => {
        this.open(res, this.session()?.isNew);
        return true;
      })
      .catch(() => {
        this.clear();
        return false;
      })
      .finally(() => (this.refreshing = null));
    return this.refreshing;
  }

  /** The API rejected our token and a refresh failed: back to login with a notice. */
  expire(): void {
    this.clear();
    void this.router.navigate(['/login'], { queryParams: { expired: 1 } });
  }

  logout(): void {
    if (this.remote && this.session()) {
      // Best effort: the session is dropped locally either way.
      this.http.post(this.api.baseUrl + '/auth/logout', {}, { headers: CSRF, withCredentials: true }).subscribe({ error: () => undefined });
    }
    this.clear();
    this.router.navigateByUrl('/login');
  }

  // ── MPIN ──

  /** Mock mode: the MPIN set in Settings → Security, else the demo PIN. Read fresh each time. */
  private localPin(): string {
    return this.storage.get<{ pin?: string | null } | null>('settings:security', null)?.pin ?? DEMO_CREDENTIALS.pin;
  }

  /**
   * Check the MPIN before a payment or card action. In http mode the server checks it, and the
   * step-up token it returns is attached to the next `purpose` call by HttpBankingApi.
   * If the account has no MPIN yet (MPIN_NOT_SET), the "Set your MPIN" sheet opens and the
   * check is redone with the new one, so the payment carries on.
   * Throws a user-facing error when the MPIN is locked or the server can't be reached.
   */
  async verifyPin(pin: string, purpose: StepUpPurpose): Promise<PinCheck> {
    if (!this.remote) return { ok: pin === this.localPin() };
    try {
      const res = await firstValueFrom(this.http.post<{ stepUpToken: string }>(this.api.baseUrl + '/me/mpin/verify', { mpin: pin, purpose }));
      this.tokens.setStepUp(purpose, res.stepUpToken);
      this.mpinSet.set(true);
      return { ok: true };
    } catch (e) {
      const err = toBankingError(e);
      if (!(err instanceof BankingError)) throw err;
      if (err.code === 'MPIN_INVALID') return { ok: false, attemptsLeft: err.details.attemptsLeft };
      if (err.code === 'MPIN_NOT_SET') {
        this.mpinSet.set(false);
        return this.verifyPin(await this.mpinSetup.ask('set'), purpose);
      }
      throw err;
    }
  }

  /**
   * Change the MPIN (Settings → Security). Http mode: the server checks `currentPin` itself, with
   * the same attempt counter and lockout as payments (422 MPIN_INVALID {attemptsLeft}, then 423
   * MPIN_LOCKED). A weak or unchanged new PIN is 400 VALIDATION_FAILED (fields.newMpin).
   * Mock mode: Settings checks the PIN first and stores the new one in 'settings:security'.
   */
  async changePin(currentPin: string, newPin: string): Promise<void> {
    if (this.remote) await this.call(this.http.put<void>(this.api.baseUrl + '/me/mpin', { currentMpin: currentPin, newMpin: newPin }));
  }

  /**
   * Http mode: set a first MPIN, or reset a forgotten or locked one, with the account password
   * (POST /me/mpin). 422 PASSWORD_INVALID; repeated failures lock sign-in (423 ACCOUNT_LOCKED).
   */
  async setPin(password: string, newPin: string): Promise<void> {
    await this.call(this.http.post<void>(this.api.baseUrl + '/me/mpin', { password, newMpin: newPin }));
    this.mpinSet.set(true);
  }

  /** "Forgot MPIN?": the reset sheet (password, then a new MPIN). Resolves with the new MPIN. */
  resetPin(): Promise<string> {
    return this.mpinSetup.ask('reset');
  }

  /** "Set MPIN" in Settings, for an account without one. Resolves with the new MPIN. */
  setUpPin(): Promise<string> {
    return this.mpinSetup.ask('set');
  }

  // ── Password and devices (http mode) ──

  /** PUT /me/password. Signs out the other sessions. 422 PASSWORD_INVALID, 400 VALIDATION_FAILED (fields.newPassword). */
  async changePassword(currentPassword: string, newPassword: string): Promise<void> {
    await this.call(this.http.put<void>(this.api.baseUrl + '/me/password', { currentPassword, newPassword }));
  }

  listSessions(): Promise<AuthSession[]> {
    return this.call(this.http.get<AuthSession[]>(this.api.baseUrl + '/me/sessions'));
  }

  /** Sign out one session. Revoking this browser's own session signs us out here too. */
  async revokeSession(s: { id: string; current?: boolean }): Promise<void> {
    await this.call(this.http.delete<void>(`${this.api.baseUrl}/me/sessions/${encodeURIComponent(s.id)}`));
    if (s.current) {
      this.clear();
      void this.router.navigateByUrl('/login');
    }
  }

  async revokeOtherSessions(): Promise<void> {
    await this.call(this.http.post<void>(this.api.baseUrl + '/me/sessions/revoke-others', {}));
  }

  /** Text for the "Demo MPIN: …" hints next to PIN pads. */
  pinHint(): string {
    if (this.remote) return `${DEMO_CREDENTIALS.pin} on demo accounts, unless you changed it`;
    return this.localPin() === DEMO_CREDENTIALS.pin ? DEMO_CREDENTIALS.pin : 'the one you set in Settings';
  }

  // ── Internals ──

  private challenge(c: Challenge): void {
    if (!c?.challengeId) throw new BankingError('We couldn’t send a code. Please try again.');
    this.challengeId = c.challengeId;
    // Http mode: the dev server sends the code for customers only (never for SUPPORT/ADMIN, never
    // in production), so a challenge without one hides the hint instead of keeping an old code.
    if (c.devOtp || this.remote) this.devOtp.set(c.devOtp ?? null);
  }

  private open(res: AuthResponse, isNew?: boolean): void {
    this.tokens.access.set(res.accessToken);
    this.challengeId = null;
    const fresh = isNew ?? res.user.isNew;
    this.session.set({ name: res.user.name, email: res.user.email, loggedInAt: new Date().toISOString(), ...(fresh ? { isNew: true } : {}) });
    // Token refreshes reuse the answer; a new sign-in (after clear) asks again.
    if (this.mpinSet() === null) void this.loadMe();
  }

  /** GET /me: whether an MPIN is set, so Settings can offer "Set MPIN". Best effort. */
  private async loadMe(): Promise<void> {
    try {
      const me = await firstValueFrom(this.http.get<{ mpinSet?: boolean }>(this.api.baseUrl + '/me'));
      if (typeof me?.mpinSet === 'boolean') this.mpinSet.set(me.mpinSet);
    } catch {
      // Not needed to use the app: a PIN check answers MPIN_NOT_SET anyway.
    }
  }

  private clear(): void {
    this.tokens.clear();
    this.challengeId = null;
    this.session.set(null);
    if (this.remote) this.mpinSet.set(null);
  }

  private post<T = unknown>(path: string, body: unknown): Promise<T> {
    return this.call(this.http.post<T>(this.api.baseUrl + path, body));
  }

  private async call<T>(req: Observable<T>): Promise<T> {
    try {
      return await firstValueFrom(req);
    } catch (e) {
      throw toBankingError(e);
    }
  }
}

export const delay = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
