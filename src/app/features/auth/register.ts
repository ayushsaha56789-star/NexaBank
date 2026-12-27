import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal, viewChild } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { BankingError } from '../../core/api/banking.api';
import { AuthService } from '../../core/services/auth.service';
import { ToastService } from '../../core/services/toast.service';
import { Icon } from '../../shared/ui/icon';
import { OtpInput } from '../../shared/ui/otp-input';
import { AuthShell } from './auth-shell';
import { isEmail, passwordStrength } from './auth-utils';

type StepId = 'about' | 'contact' | 'verify' | 'secure';
type ErrKey = 'firstName' | 'lastName' | 'dob' | 'email' | 'phone' | 'city' | 'password' | 'confirm' | 'terms';

interface StepMeta {
  id: StepId;
  label: string;
  icon: string;
}

export const PLANS = {
  standard: { name: 'Standard', price: 'Free forever', icon: 'wallet' },
  plus: { name: 'Plus', price: '₹99 / month', icon: 'gem' },
  premier: { name: 'Premier', price: '₹299 / month', icon: 'crown' },
} as const;
export type PlanId = keyof typeof PLANS;

const CITIES = ['Bengaluru', 'Mumbai', 'Delhi NCR', 'Hyderabad', 'Chennai', 'Pune', 'Kolkata', 'Ahmedabad', 'Jaipur', 'Kochi', 'Other'];
const RESEND_SECONDS = 30;

@Component({
  selector: 'nx-register',
  imports: [RouterLink, AuthShell, Icon, OtpInput],
  templateUrl: './register.html',
  styleUrl: './auth.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class RegisterPage {
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);
  /** Http mode: sign-ups are stored on the server, so the terms say so. */
  protected readonly remote = this.auth.remote;

  protected readonly steps: StepMeta[] = [
    { id: 'about', label: 'About you', icon: 'user-round' },
    { id: 'contact', label: 'Contact', icon: 'phone' },
    { id: 'verify', label: 'Verify', icon: 'smartphone' },
    { id: 'secure', label: 'Password', icon: 'lock' },
  ];
  protected readonly cities = CITIES;
  protected readonly plans = PLANS;
  /** The code to hint at on the verify step: the demo code, or the one a dev backend returns. */
  protected readonly devOtp = this.auth.devOtp;

  protected readonly index = signal(0);
  protected readonly step = computed(() => this.steps[this.index()].id);
  protected readonly done = signal(false);
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  /** The server said the email is already registered (http mode): offer "Log in instead". */
  protected readonly emailTaken = signal(false);
  /** Which steps have had "Continue" pressed, so errors show only after an attempt. */
  private readonly attempted = signal<Partial<Record<StepId, boolean>>>({});
  protected readonly tried = (id: StepId) => !!this.attempted()[id];

  protected readonly plan = signal<PlanId>('standard');

  // Step 1
  protected readonly firstName = signal('');
  protected readonly lastName = signal('');
  protected readonly dob = signal('');
  protected readonly maxDob = isoDate(yearsAgo(18));
  // Step 2
  protected readonly email = signal('');
  protected readonly phone = signal('');
  protected readonly city = signal('');
  // Step 3
  protected readonly otp = signal('');
  protected readonly otpInvalid = signal(false);
  protected readonly resendIn = signal(RESEND_SECONDS);
  private timer?: ReturnType<typeof setInterval>;
  private readonly otpRef = viewChild(OtpInput);
  // Step 4
  protected readonly password = signal('');
  protected readonly confirm = signal('');
  protected readonly showPassword = signal(false);
  protected readonly terms = signal(false);
  protected readonly termsOpen = signal(false);
  protected readonly strength = computed(() => passwordStrength(this.password()));

  protected readonly errors = computed<Record<ErrKey, string>>(() => {
    const name = (v: string, what: string) => (!v.trim() ? `Enter your ${what}` : /^[A-Za-z][A-Za-z .'-]{0,39}$/.test(v.trim()) ? '' : 'Use letters only');
    const dob = this.dob();
    const email = this.email().trim();
    const phone = this.phone();
    return {
      firstName: name(this.firstName(), 'first name'),
      lastName: name(this.lastName(), 'last name'),
      dob: !dob ? 'Enter your date of birth' : dob > this.maxDob ? 'You must be 18 or older to open an account' : dob < '1900-01-01' ? 'Check the year' : '',
      email: !email ? 'Enter your email address' : !isEmail(email) ? 'That doesn’t look like a valid email' : this.auth.emailExists(email) ? 'An account with this email already exists' : '',
      phone: !phone ? 'Enter your mobile number' : /^[6-9]\d{9}$/.test(phone) ? '' : 'Enter a valid 10-digit Indian mobile number',
      city: this.city() ? '' : 'Choose your city',
      password: this.strength().score < 3 ? 'Choose a stronger password' : '',
      confirm: !this.confirm() ? 'Re-enter your password' : this.confirm() !== this.password() ? 'Passwords don’t match' : '',
      terms: this.terms() ? '' : 'Please accept the terms to continue',
    };
  });

  protected readonly fieldsFor: Record<StepId, (ErrKey)[]> = {
    about: ['firstName', 'lastName', 'dob'],
    contact: ['email', 'phone', 'city'],
    verify: [],
    secure: ['password', 'confirm', 'terms'],
  };

  protected readonly maskedPhone = computed(() => {
    const p = this.phone();
    return p.length === 10 ? `+91 ${p.slice(0, 2)}••• ••${p.slice(7)}` : '+91';
  });
  protected readonly age = computed(() => {
    if (!this.dob()) return 0;
    const d = new Date(this.dob());
    const now = new Date();
    return now.getFullYear() - d.getFullYear() - (now < new Date(now.getFullYear(), d.getMonth(), d.getDate()) ? 1 : 0);
  });

  constructor() {
    inject(DestroyRef).onDestroy(() => clearInterval(this.timer));
    const plan = inject(ActivatedRoute).snapshot.queryParamMap.get('plan');
    if (plan && plan in PLANS) this.plan.set(plan as PlanId);
  }

  protected err(field: ErrKey): string {
    return this.tried(this.step()) ? this.errors()[field] : '';
  }

  protected set(sig: { set(v: string): void }, e: Event): void {
    sig.set((e.target as HTMLInputElement).value);
    this.error.set('');
    this.emailTaken.set(false);
  }

  protected setPhone(e: Event): void {
    const el = e.target as HTMLInputElement;
    const digits = el.value.replace(/\D/g, '').replace(/^91(?=\d{10})/, '').slice(0, 10);
    el.value = digits;
    this.phone.set(digits);
  }

  protected goTo(i: number): void {
    // Only completed steps can be revisited from the stepper.
    if (i < this.index() && !this.busy()) {
      this.error.set('');
      this.index.set(i);
    }
  }

  protected back(): void {
    this.goTo(this.index() - 1);
  }

  protected async next(): Promise<void> {
    const id = this.step();
    this.attempted.update((a) => ({ ...a, [id]: true }));
    this.error.set('');
    if (this.fieldsFor[id].some((f) => this.errors()[f])) return;

    if (id === 'contact') {
      this.busy.set(true);
      this.emailTaken.set(false);
      try {
        await this.auth.startRegistration({ firstName: cap(this.firstName()), lastName: cap(this.lastName()), email: this.email().trim(), phone: this.phone() });
      } catch (e) {
        this.error.set((e as Error).message);
        this.emailTaken.set(e instanceof BankingError && e.code === 'EMAIL_TAKEN');
        return;
      } finally {
        this.busy.set(false);
      }
      this.otp.set('');
      this.startResendTimer();
      this.toast.success('Code sent', `We texted a 6-digit code to ${this.maskedPhone()}.`);
    }
    if (id === 'verify') {
      await this.verify();
      return;
    }
    if (id === 'secure') {
      await this.create();
      return;
    }
    this.index.update((i) => i + 1);
  }

  protected async verify(code = this.otp()): Promise<void> {
    if (code.length < 6 || this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      await this.auth.verifyRegistration(code);
    } catch (e) {
      const why = e instanceof BankingError ? e.code : undefined;
      if (why === 'EMAIL_TAKEN') {
        // Http mode: the code was right, but the email is registered. Nothing to retry here.
        this.emailTaken.set(true);
        this.error.set('This email already has an account. Sign in instead.');
        return;
      }
      if (why === 'OTP_EXPIRED') {
        this.codeExpired();
        return;
      }
      this.error.set((e as Error).message);
      this.otpInvalid.set(true);
      setTimeout(() => {
        this.otpInvalid.set(false);
        this.otpRef()?.clear();
      }, 420);
      return;
    } finally {
      this.busy.set(false);
    }
    clearInterval(this.timer);
    this.toast.success('Mobile number verified');
    this.index.set(3);
  }

  protected fillDemoOtp(): void {
    const code = this.devOtp();
    if (!code) return;
    this.otp.set(code);
    this.verify(code);
  }

  protected async resend(): Promise<void> {
    if (this.resendIn() > 0 || this.busy()) return;
    this.otpRef()?.clear();
    this.error.set('');
    try {
      await this.auth.resendOtp();
    } catch (e) {
      const err = e as Error;
      const why = err instanceof BankingError ? err.code : undefined;
      if (why === 'RESEND_TOO_SOON') {
        // The server's clock wins: count down what it says is left.
        this.startResendTimer((err as BankingError).details.retryAfter);
      } else if (why === 'OTP_EXPIRED') {
        this.codeExpired();
      } else {
        this.error.set(err.message);
      }
      return;
    }
    this.startResendTimer();
    this.toast.success('New code sent', `Check your messages on ${this.maskedPhone()}.`);
  }

  /** The sign-up code ran out (http mode, OTP_EXPIRED): back to Contact, where Continue sends a new one. */
  private codeExpired(): void {
    clearInterval(this.timer);
    this.otp.set('');
    this.index.set(1);
    this.error.set('Your code expired. Check your details and press Continue for a new one.');
  }

  private startResendTimer(seconds = RESEND_SECONDS): void {
    clearInterval(this.timer);
    this.resendIn.set(Math.max(1, Math.ceil(seconds)));
    this.timer = setInterval(() => {
      this.resendIn.update((s) => Math.max(0, s - 1));
      if (this.resendIn() === 0) clearInterval(this.timer);
    }, 1000);
  }

  private async create(): Promise<void> {
    this.busy.set(true);
    try {
      await this.auth.register({
        firstName: cap(this.firstName()),
        lastName: cap(this.lastName()),
        email: this.email().trim(),
        phone: this.phone(),
        password: this.password(),
      });
      this.done.set(true);
    } catch (e) {
      if (e instanceof BankingError && e.code === 'OTP_EXPIRED') this.codeExpired();
      else this.error.set((e as Error).message);
    } finally {
      this.busy.set(false);
    }
  }

  protected finish(): void {
    this.router.navigateByUrl('/app/dashboard');
  }

  /** Random but valid sample details, so reviewers can click through quickly. */
  protected autofill(): void {
    const id = this.step();
    if (id === 'about') {
      this.firstName.set('Diya');
      this.lastName.set('Kapoor');
      this.dob.set('1998-04-16');
    } else if (id === 'contact') {
      this.email.set(`diya.kapoor${Math.floor(Math.random() * 900 + 100)}@example.com`);
      this.phone.set('9000000000');
      this.city.set('Pune');
    } else if (id === 'secure') {
      this.password.set('Diya@Nexa2026');
      this.confirm.set('Diya@Nexa2026');
      this.terms.set(true);
    }
  }
}

function yearsAgo(n: number): Date {
  const d = new Date();
  d.setFullYear(d.getFullYear() - n);
  return d;
}

function isoDate(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

const cap = (s: string) =>
  s
    .trim()
    .split(/\s+/)
    .map((w) => w[0].toUpperCase() + w.slice(1).toLowerCase())
    .join(' ');
