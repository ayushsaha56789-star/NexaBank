import { Injectable, computed, inject } from '@angular/core';
import { Router } from '@angular/router';
import { StorageService } from './storage.service';

export interface Session {
  name: string;
  email: string;
  loggedInAt: string;
  /** True for an account created via the register flow in this browser. */
  isNew?: boolean;
}

export interface RegisteredUser {
  firstName: string;
  lastName: string;
  email: string;
  phone: string;
  password: string;
}

export const DEMO_CREDENTIALS = { email: 'aarav.sharma@example.com', password: 'Nexa@2026', otp: '246810', pin: '1234' };

/**
 * Mock authentication. On a real backend `login` would POST to
 * /api/auth/login and receive a JWT; the session shape stays the same.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly storage = inject(StorageService);
  private readonly router = inject(Router);

  readonly session = this.storage.persisted<Session | null>('session', null);
  readonly isLoggedIn = computed(() => this.session() !== null);

  /** Step 1 — validate credentials. Resolves when an OTP has been "sent". */
  async verifyCredentials(email: string, password: string): Promise<void> {
    await delay(900);
    const users = this.storage.get<RegisteredUser[]>('users', []);
    const known =
      (email.trim().toLowerCase() === DEMO_CREDENTIALS.email && password === DEMO_CREDENTIALS.password) ||
      users.some((u) => u.email.toLowerCase() === email.trim().toLowerCase() && u.password === password);
    if (!known) throw new Error('The email or password you entered is incorrect.');
  }

  /** Step 2 — verify OTP and open the session. */
  async completeLogin(email: string, otp: string): Promise<void> {
    await delay(700);
    if (otp !== DEMO_CREDENTIALS.otp) throw new Error('That code doesn’t match. Please try again.');
    const user = this.storage.get<RegisteredUser[]>('users', []).find((u) => u.email.toLowerCase() === email.toLowerCase());
    this.session.set({
      name: user ? `${user.firstName} ${user.lastName}` : 'Aarav Sharma',
      email: user?.email ?? DEMO_CREDENTIALS.email,
      loggedInAt: new Date().toISOString(),
    });
  }

  /**
   * The MPIN payments are checked against: the one set in Settings → Security, else the demo PIN.
   * Read fresh each time so a change in Settings applies at once. A real backend verifies it server-side.
   */
  currentPin(): string {
    return this.storage.get<{ pin?: string | null } | null>('settings:security', null)?.pin ?? DEMO_CREDENTIALS.pin;
  }

  checkPin(pin: string): boolean {
    return pin === this.currentPin();
  }

  /** Text for the "Demo PIN: …" hints next to PIN pads. */
  pinHint(): string {
    return this.currentPin() === DEMO_CREDENTIALS.pin ? DEMO_CREDENTIALS.pin : 'the MPIN you set in Settings';
  }

  /** Used by the register flow to stop duplicate sign-ups early. */
  emailExists(email: string): boolean {
    const e = email.trim().toLowerCase();
    return e === DEMO_CREDENTIALS.email || this.storage.get<RegisteredUser[]>('users', []).some((u) => u.email.toLowerCase() === e);
  }

  async register(user: RegisteredUser): Promise<void> {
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

  logout(): void {
    this.session.set(null);
    this.router.navigateByUrl('/login');
  }
}

export const delay = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
