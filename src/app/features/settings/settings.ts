import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, ElementRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { UserProfile } from '../../core/models/banking.models';
import { API_CONFIG } from '../../core/api/api.config';
import { BankingError } from '../../core/api/banking.api';
import { AuthService, AuthSession, DEMO_CREDENTIALS } from '../../core/services/auth.service';
import { BankStore } from '../../core/services/bank.store';
import { I18nService, LANGUAGES, Lang } from '../../core/services/i18n.service';
import { CHECKLIST, OnboardingService } from '../../core/services/onboarding.service';
import { StorageService } from '../../core/services/storage.service';
import { ThemePreference, ThemeService } from '../../core/services/theme.service';
import { ToastService } from '../../core/services/toast.service';
import { LayoutService } from '../../layout/layout.service';
import { TooltipDirective } from '../../shared/directives/tooltip.directive';
import { Avatar } from '../../shared/ui/avatar';
import { Icon } from '../../shared/ui/icon';
import { Modal } from '../../shared/ui/modal';
import { isWeakPin } from '../../shared/ui/mpin-setup-outlet';
import { PinPad } from '../../shared/ui/pin-pad';
import { copyText } from '../../shared/utils/files';

type SectionId = 'profile' | 'appearance' | 'language' | 'notifications' | 'security' | 'privacy' | 'data';

interface Section {
  id: SectionId;
  label: string;
  hint: string;
  icon: string;
}

const SECTIONS: Section[] = [
  { id: 'profile', label: 'Profile', hint: 'Name, contact and KYC', icon: 'user-round' },
  { id: 'appearance', label: 'Appearance', hint: 'Theme and layout', icon: 'sun' },
  { id: 'language', label: 'Language', hint: 'App language', icon: 'languages' },
  { id: 'notifications', label: 'Notifications', hint: 'Alerts and quiet hours', icon: 'bell' },
  { id: 'security', label: 'Security', hint: 'MPIN, 2FA and devices', icon: 'shield-check' },
  { id: 'privacy', label: 'Privacy', hint: 'Privacy mode and your data', icon: 'eye-off' },
  { id: 'data', label: 'Demo & onboarding', hint: 'Tour, checklist and reset', icon: 'compass' },
];

type NotifKey = 'credit' | 'debit' | 'security' | 'reminders' | 'offers';
type Channel = 'push' | 'email' | 'sms';

interface NotifPrefs {
  kinds: Record<NotifKey, boolean>;
  channels: Record<Channel, boolean>;
  quiet: boolean;
  quietFrom: string;
  quietTo: string;
}

const NOTIF_DEFAULTS: NotifPrefs = {
  kinds: { credit: true, debit: true, security: true, reminders: true, offers: false },
  channels: { push: true, email: true, sms: true },
  quiet: false,
  quietFrom: '22:00',
  quietTo: '07:00',
};

const NOTIF_KINDS: { key: NotifKey; label: string; hint: string; icon: string; tone?: string; locked?: boolean }[] = [
  { key: 'credit', label: 'Money received', hint: 'Salary, refunds and incoming transfers', icon: 'arrow-down-left', tone: 'pos' },
  { key: 'debit', label: 'Money sent and spent', hint: 'Transfers, UPI and card payments', icon: 'arrow-up-right', tone: 'neg' },
  { key: 'security', label: 'Security alerts', hint: 'New logins, PIN changes and card blocks. Always on for your safety.', icon: 'shield-alert', tone: 'warn', locked: true },
  { key: 'reminders', label: 'Bill and EMI reminders', hint: 'A heads-up 3 days before anything is due', icon: 'calendar-clock' },
  { key: 'offers', label: 'Offers and rewards', hint: 'Cashback, partner offers and new features', icon: 'gift' },
];

const CHANNELS: { key: Channel; label: string; icon: string }[] = [
  { key: 'push', label: 'In-app', icon: 'bell' },
  { key: 'email', label: 'Email', icon: 'mail' },
  { key: 'sms', label: 'SMS', icon: 'smartphone' },
];

interface Device {
  id: string;
  name: string;
  kind: 'laptop' | 'smartphone';
  place: string;
  lastActive: string;
  current?: boolean;
}

interface SecurityPrefs {
  /** Mock mode only: a changed MPIN is stored here; AuthService.verifyPin reads it for cards, transfers and UPI. */
  pin: string | null;
  pinChangedAt: string | null;
  twoFactor: boolean;
  biometric: boolean;
  loginAlerts: boolean;
  devices: Device[];
}

const hoursAgo = (h: number) => new Date(Date.now() - h * 3600_000).toISOString();

const SECURITY_DEFAULTS = (): SecurityPrefs => ({
  pin: null,
  pinChangedAt: null,
  twoFactor: true,
  biometric: false,
  loginAlerts: true,
  devices: [
    { id: 'd-this', name: 'Chrome on Windows', kind: 'laptop', place: 'Bengaluru, IN', lastActive: new Date().toISOString(), current: true },
    { id: 'd-phone', name: 'NexaBank app · Pixel 8', kind: 'smartphone', place: 'Bengaluru, IN', lastActive: hoursAgo(3) },
    { id: 'd-ipad', name: 'Safari on iPad', kind: 'laptop', place: 'Mysuru, IN', lastActive: hoursAgo(52) },
    { id: 'd-office', name: 'Edge on Windows', kind: 'laptop', place: 'Pune, IN', lastActive: hoursAgo(24 * 9) },
  ],
});

/** LocalStorage keys that hold demo banking data (cleared by "Reset demo data"). */
const DEMO_DATA_KEYS = ['bank', 'cards:blocked', 'savings-rules', 'upiLite', 'upiLiteHistory', 'upiRequests', 'assistant:chat', 'settings:notifications', 'settings:security'];

type PinStep = 'old' | 'new' | 'confirm' | 'done';

/** Http mode: a server session (GET /me/sessions) shown like the demo devices. */
const toDevice = (s: AuthSession): Device => ({
  id: s.id,
  name: s.device,
  // The server labels devices "<Browser> on <OS>", e.g. "Safari on iOS".
  kind: /android|\bios\b|iphone|ipad|mobile|\bapp\b/i.test(s.device) ? 'smartphone' : 'laptop',
  place: s.ip ? `IP ${s.ip}` : 'Location unknown',
  lastActive: s.lastSeenAt,
  current: s.current,
});

interface PasswordErrors {
  current?: string;
  next?: string;
  confirm?: string;
  form?: string;
}

interface ProfileDraft {
  firstName: string;
  lastName: string;
  email: string;
  phone: string;
  address: string;
  city: string;
}

const digitsOf = (phone: string) => phone.replace(/\D/g, '').replace(/^91(?=\d{10}$)/, '');
const formatPhone = (d: string) => `+91 ${d.slice(0, 5)} ${d.slice(5)}`;

@Component({
  selector: 'nx-settings',
  imports: [DatePipe, Icon, Avatar, Modal, PinPad, TooltipDirective],
  templateUrl: './settings.html',
  styleUrl: './settings.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class SettingsPage {
  protected readonly store = inject(BankStore);
  protected readonly auth = inject(AuthService);
  protected readonly theme = inject(ThemeService);
  protected readonly i18n = inject(I18nService);
  protected readonly onboarding = inject(OnboardingService);
  protected readonly layout = inject(LayoutService);
  private readonly storage = inject(StorageService);
  private readonly toast = inject(ToastService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  // Http mode has no demo data to reset: that section is just the intro, tour and log out.
  protected readonly sections =
    inject(API_CONFIG).mode === 'http' ? SECTIONS.map((s) => (s.id === 'data' ? { ...s, label: 'Getting started', hint: 'Tour, checklist and log out' } : s)) : SECTIONS;
  protected readonly section = signal<SectionId>('profile');
  protected readonly current = computed(() => this.sections.find((s) => s.id === this.section())!);

  // ── Profile ──
  protected readonly profile = this.store.profile;
  protected readonly editing = signal(false);
  protected readonly draft = signal<ProfileDraft>({ firstName: '', lastName: '', email: '', phone: '', address: '', city: '' });
  protected readonly touched = signal(false);
  protected readonly saving = signal(false);
  protected readonly showPan = signal(false);
  protected readonly profileReviewed = computed(() => !!this.onboarding.state().checklist.profile);

  protected readonly errors = computed(() => {
    const d = this.draft();
    const place = {
      address: d.address.trim().length >= 8 ? '' : 'Enter your full address.',
      city: d.city.trim().length >= 3 ? '' : 'Enter your city, state and PIN code.',
    };
    // Http mode: name, email and mobile are read-only (KYC-verified, and the mobile comes masked).
    if (this.remote) return { firstName: '', lastName: '', email: '', phone: '', ...place };
    return {
      firstName: !d.firstName.trim() ? 'Enter your first name.' : /^[A-Za-z][A-Za-z .'-]{0,39}$/.test(d.firstName.trim()) ? '' : 'Use letters only.',
      lastName: !d.lastName.trim() ? 'Enter your last name.' : /^[A-Za-z][A-Za-z .'-]{0,39}$/.test(d.lastName.trim()) ? '' : 'Use letters only.',
      email: /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/.test(d.email.trim()) ? '' : 'Enter a valid email address.',
      phone: /^[6-9]\d{9}$/.test(d.phone) ? '' : 'Enter a valid 10-digit Indian mobile number.',
      ...place,
    };
  });
  protected readonly valid = computed(() => Object.values(this.errors()).every((e) => !e));
  protected readonly dirty = computed(() => {
    const p = this.profile();
    const d = this.draft();
    if (!p) return false;
    if (this.remote) return p.address !== d.address.trim() || p.city !== d.city.trim();
    return (
      p.firstName !== d.firstName.trim() ||
      p.lastName !== d.lastName.trim() ||
      p.email !== d.email.trim() ||
      digitsOf(p.phone) !== d.phone ||
      p.address !== d.address.trim() ||
      p.city !== d.city.trim()
    );
  });
  protected readonly maskedPan = computed(() => {
    const pan = this.profile()?.pan ?? '';
    // The backend only ever sends the PAN masked.
    if (this.remote) return pan;
    return this.showPan() ? pan : pan.slice(0, 2) + '•••••' + pan.slice(-3);
  });
  protected readonly age = computed(() => {
    const dob = this.profile()?.dob;
    if (!dob) return 0;
    const d = new Date(dob);
    const now = new Date();
    return now.getFullYear() - d.getFullYear() - (now < new Date(now.getFullYear(), d.getMonth(), d.getDate()) ? 1 : 0);
  });

  // ── Appearance ──
  protected readonly themes: { id: ThemePreference; label: string; hint: string; icon: string }[] = [
    { id: 'light', label: 'Light', hint: 'Bright and clean', icon: 'sun' },
    { id: 'dark', label: 'Dark', hint: 'Easy on the eyes at night', icon: 'moon' },
    { id: 'system', label: 'System', hint: 'Follows your device', icon: 'monitor' },
  ];

  // ── Language ──
  protected readonly languages = LANGUAGES;

  // ── Notifications ──
  protected readonly notif = this.storage.persisted<NotifPrefs>('settings:notifications', NOTIF_DEFAULTS);
  protected readonly notifKinds = NOTIF_KINDS;
  protected readonly channels = CHANNELS;
  protected readonly notifOnCount = computed(() => Object.values(this.notif().kinds).filter(Boolean).length);

  // ── Security ──
  protected readonly sec = this.storage.persisted<SecurityPrefs>('settings:security', SECURITY_DEFAULTS());
  /** Http mode: the server's sessions, null until loaded. Mock mode keeps the demo list in `sec`. */
  private readonly remoteDevices = signal<Device[] | null>(null);
  protected readonly devicesError = signal('');
  protected readonly devices = computed(() => (this.remote ? (this.remoteDevices() ?? []) : this.sec().devices));
  protected readonly devicesLoading = computed(() => this.remote && this.remoteDevices() === null && !this.devicesError());
  protected readonly otherDevices = computed(() => this.devices().filter((d) => !d.current));
  protected readonly lastLogin = computed(() => this.auth.session()?.loggedInAt ?? null);
  protected readonly securityScore = computed(() => {
    const s = this.sec();
    let score = 40;
    if (s.twoFactor) score += 25;
    if (s.biometric) score += 15;
    if (s.loginAlerts) score += 10;
    if (s.pinChangedAt) score += 10;
    return score;
  });

  protected readonly pinOpen = signal(false);
  protected readonly pinStep = signal<PinStep>('old');
  protected readonly pinError = signal('');
  protected readonly pinAttempts = signal(0);
  private newPin = '';
  private oldPin = '';
  /** Http mode: the backend checks the MPIN and keeps KYC details (name, email, phone, PAN) locked. */
  protected readonly remote = inject(API_CONFIG).mode === 'http';
  private readonly pad = viewChild(PinPad);
  private readonly padEl = viewChild(PinPad, { read: ElementRef });
  /** Hint under the PIN pad. Http mode can't know whether the server-side MPIN was changed. */
  protected readonly demoPinHint = computed(() => (this.remote ? this.auth.pinHint() : this.sec().pin ? 'the one you set' : DEMO_CREDENTIALS.pin));

  /** Http mode, an account without an MPIN yet (a new customer outside the demo). */
  protected readonly mpinMissing = computed(() => this.remote && this.auth.mpinSet() === false);

  // Change password (http mode)
  protected readonly pwOpen = signal(false);
  protected readonly pwCurrent = signal('');
  protected readonly pwNew = signal('');
  protected readonly pwConfirm = signal('');
  protected readonly pwShow = signal(false);
  protected readonly pwBusy = signal(false);
  protected readonly pwErrors = signal<PasswordErrors>({});

  protected readonly twoFaOffOpen = signal(false);
  protected readonly signOutAllOpen = signal(false);

  // ── Privacy & data ──
  protected readonly hasChat = signal(this.storage.get<unknown[]>('assistant:chat', []).length > 0);
  protected readonly resetOpen = signal(false);
  protected readonly resetting = signal(false);
  protected readonly logoutOpen = signal(false);
  protected readonly checklistTotal = CHECKLIST.length;

  constructor() {
    if (this.remote) void this.loadDevices();

    // Load the profile into the edit form whenever we are not mid-edit.
    effect(() => {
      const p = this.profile();
      if (p && !untracked(this.editing)) this.resetDraft(p);
    });

    // Focus the PIN pad on each step so the physical keyboard works straight away.
    effect(() => {
      const el = this.padEl()?.nativeElement as HTMLElement | undefined;
      this.pinStep();
      // After the modal's own dialog focus (30ms).
      if (el && this.pinOpen()) setTimeout(() => el.focus({ preventScroll: true }), 120);
    });

    // Mobile chip nav: keep the active chip in view.
    effect(() => {
      this.section();
      setTimeout(() => {
        const list = document.querySelector<HTMLElement>('nx-settings .nav-list');
        const chip = list?.querySelector<HTMLElement>('.nav-item.active');
        if (!list || !chip || list.scrollWidth <= list.clientWidth) return;
        list.scrollTo({ left: chip.offsetLeft - (list.clientWidth - chip.offsetWidth) / 2, behavior: 'smooth' });
      });
    });

    // ?section=<id> deep link (also works when already on this page, e.g. from a notification).
    this.route.queryParamMap.pipe(takeUntilDestroyed()).subscribe((q) => {
      const id = q.get('section') as SectionId | null;
      if (!id) return;
      if (SECTIONS.some((s) => s.id === id)) this.section.set(id);
      this.router.navigate([], { queryParams: {}, replaceUrl: true });
    });
  }

  protected select(id: SectionId): void {
    this.section.set(id);
  }

  // ── Profile ──
  private resetDraft(p: UserProfile): void {
    // Http mode shows the masked mobile as sent ("••••• •0000" after the +91 prefix); it can't be edited there.
    const phone = this.remote ? p.phone.replace(/^\+91\s*/, '') : digitsOf(p.phone);
    this.draft.set({ firstName: p.firstName, lastName: p.lastName, email: p.email, phone, address: p.address, city: p.city });
    this.touched.set(false);
  }

  protected startEdit(): void {
    const p = this.profile();
    if (p) this.resetDraft(p);
    this.editing.set(true);
    setTimeout(() => document.getElementById(this.remote ? 'pf-address' : 'pf-first')?.focus(), 50);
  }

  protected cancelEdit(): void {
    const p = this.profile();
    if (p) this.resetDraft(p);
    this.editing.set(false);
  }

  protected setField(key: keyof ProfileDraft, e: Event): void {
    let v = (e.target as HTMLInputElement).value;
    if (key === 'phone') {
      v = v.replace(/\D/g, '').slice(0, 10);
      (e.target as HTMLInputElement).value = v;
    }
    this.draft.update((d) => ({ ...d, [key]: v }));
  }

  protected async saveProfile(): Promise<void> {
    this.touched.set(true);
    const p = this.profile();
    if (!p || !this.valid() || this.saving()) return;
    if (!this.dirty()) {
      this.editing.set(false);
      return;
    }
    const d = this.draft();
    const contactChanged = !this.remote && (p.email !== d.email.trim() || digitsOf(p.phone) !== d.phone);
    const place = { address: d.address.trim(), city: d.city.trim() };
    this.saving.set(true);
    try {
      await this.store.updateProfile(
        this.remote
          ? { ...p, ...place }
          : { ...p, firstName: d.firstName.trim(), lastName: d.lastName.trim(), email: d.email.trim(), phone: formatPhone(d.phone), ...place },
      );
      this.editing.set(false);
      this.onboarding.complete('profile');
      this.toast.success('Profile updated', 'Your details are saved.');
      if (contactChanged) {
        void this.store.notify({
          kind: 'security',
          title: 'Contact details changed',
          body: 'Your email or mobile number was updated from Settings. If this wasn’t you, call us right away.',
          link: '/app/settings',
        });
      }
    } catch {
      this.toast.error('Could not save', 'Please try again.');
    } finally {
      this.saving.set(false);
    }
  }

  protected confirmProfile(): void {
    this.onboarding.complete('profile');
    this.toast.success('Thanks for checking', 'Your profile is ticked off the getting-started list.');
  }

  protected async copy(text: string, label: string): Promise<void> {
    if (await copyText(text)) this.toast.success(`${label} copied`, text);
    else this.toast.error('Could not copy', 'Your browser blocked clipboard access.');
  }

  // ── Appearance & language ──
  protected setTheme(id: ThemePreference, e: MouseEvent): void {
    if (this.theme.preference() === id) return;
    this.theme.set(id, { x: e.clientX, y: e.clientY });
    const label = this.themes.find((t) => t.id === id)!.label;
    this.toast.success(`${label} theme on`, id === 'system' ? 'NexaBank now follows your device setting.' : undefined);
  }

  protected setCompact(on: boolean): void {
    this.layout.collapsed.set(on);
    this.toast.success(on ? 'Compact sidebar on' : 'Full sidebar on', 'Applies on larger screens.');
  }

  protected setLang(code: Lang): void {
    if (this.i18n.lang() === code) return;
    this.i18n.lang.set(code);
    const l = LANGUAGES.find((x) => x.code === code)!;
    this.toast.success(code === 'hi' ? 'भाषा बदल दी गई' : 'Language changed', `${l.label} · ${l.native}`);
  }

  // ── Notifications ──
  protected setKind(key: NotifKey, on: boolean): void {
    if (key === 'security') return;
    this.notif.update((n) => ({ ...n, kinds: { ...n.kinds, [key]: on } }));
    const label = NOTIF_KINDS.find((k) => k.key === key)!.label;
    this.toast.success(`${label} ${on ? 'on' : 'off'}`);
  }

  protected setChannel(key: Channel, on: boolean): void {
    const next = { ...this.notif().channels, [key]: on };
    if (!Object.values(next).some(Boolean)) {
      this.toast.warning('Keep one channel on', 'We need at least one way to reach you.');
      return;
    }
    this.notif.update((n) => ({ ...n, channels: next }));
    this.toast.success(`${CHANNELS.find((c) => c.key === key)!.label} alerts ${on ? 'on' : 'off'}`);
  }

  protected setQuiet(on: boolean): void {
    this.notif.update((n) => ({ ...n, quiet: on }));
    const n = this.notif();
    this.toast.success(on ? 'Quiet hours on' : 'Quiet hours off', on ? `Non-urgent alerts are held from ${n.quietFrom} to ${n.quietTo}. Security alerts still come through.` : undefined);
  }

  protected setQuietTime(which: 'quietFrom' | 'quietTo', e: Event): void {
    const v = (e.target as HTMLSelectElement).value;
    this.notif.update((n) => ({ ...n, [which]: v }));
    this.toast.success('Quiet hours updated', `${this.notif().quietFrom} to ${this.notif().quietTo}`);
  }

  protected readonly hours = Array.from({ length: 24 }, (_, h) => `${String(h).padStart(2, '0')}:00`);

  // ── Security ──
  protected openPin(): void {
    this.pinStep.set('old');
    this.pinError.set('');
    this.pinAttempts.set(0);
    this.newPin = '';
    this.oldPin = '';
    this.pinOpen.set(true);
  }

  protected async onPin(pin: string): Promise<void> {
    const step = this.pinStep();
    if (step === 'old') {
      // Http mode: PUT /me/mpin checks the current PIN at the end, so a wrong one counts once.
      const check = this.remote ? { ok: true, attemptsLeft: undefined } : await this.auth.verifyPin(pin, 'PAYMENT');
      if (!check.ok) {
        const tries = this.pinAttempts() + 1;
        this.pinAttempts.set(tries);
        this.pad()?.reject();
        const left = check.attemptsLeft ?? 3 - tries;
        if (left <= 0) {
          this.pinOpen.set(false);
          this.toast.error('Too many wrong attempts', 'For your safety, try again in a little while.');
        } else {
          this.pinError.set(`That’s not your current MPIN. ${left} ${left === 1 ? 'try' : 'tries'} left.`);
        }
        return;
      }
      this.oldPin = pin;
      this.pinError.set('');
      this.pinStep.set('new');
    } else if (step === 'new') {
      const weak = isWeakPin(pin);
      if (pin === this.oldPin) {
        this.pad()?.reject();
        this.pinError.set('Choose a PIN different from your current one.');
        return;
      }
      if (weak) {
        this.pad()?.reject();
        this.pinError.set('Too easy to guess. Avoid repeated or sequential digits.');
        return;
      }
      this.newPin = pin;
      this.pinError.set('');
      this.pinStep.set('confirm');
    } else if (step === 'confirm') {
      if (pin !== this.newPin) {
        this.pad()?.reject();
        this.pinError.set('The PINs don’t match. Enter your new MPIN again.');
        this.pinStep.set('new');
        this.newPin = '';
        return;
      }
      try {
        await this.auth.changePin(this.oldPin, pin);
      } catch (e) {
        this.pad()?.reject();
        this.newPin = '';
        const err = e as Error;
        const code = err instanceof BankingError ? err.code : undefined;
        if (code === 'MPIN_INVALID') {
          // The server only checks the current PIN now: back to step 1.
          const left = (err as BankingError).details.attemptsLeft;
          this.oldPin = '';
          this.pinError.set(left === undefined ? 'That’s not your current MPIN.' : `That’s not your current MPIN. ${left} ${left === 1 ? 'try' : 'tries'} left.`);
          this.pinStep.set('old');
        } else if (code === 'MPIN_LOCKED') {
          this.pinOpen.set(false);
          this.toast.show('error', 'MPIN locked', err.message, { label: 'Reset MPIN', run: () => void this.forgotPin() });
        } else if (code === 'MPIN_NOT_SET') {
          this.pinOpen.set(false);
          void this.setUpPin();
        } else {
          this.pinError.set((code === 'VALIDATION_FAILED' && (err as BankingError).details.fields?.['newMpin']) || err.message);
          this.pinStep.set('new');
        }
        return;
      }
      // Http mode: the server holds the MPIN; only the date is kept here for the security score.
      this.sec.update((s) => ({ ...s, pin: this.remote ? null : pin, pinChangedAt: new Date().toISOString() }));
      this.oldPin = '';
      this.pinError.set('');
      this.pinStep.set('done');
      this.toast.success('MPIN changed', 'Use your new MPIN next time you sign in.');
      void this.store.notify({ kind: 'security', title: 'MPIN changed', body: 'Your NexaBank MPIN was changed from Settings. If this wasn’t you, block your account now.', link: '/app/settings?section=security' });
    }
  }

  /** Http mode, no MPIN yet: password, then a new MPIN (POST /me/mpin). */
  protected async setUpPin(): Promise<void> {
    try {
      await this.auth.setUpPin();
    } catch {
      return; // Cancelled, or the sheet already said why.
    }
    this.sec.update((s) => ({ ...s, pinChangedAt: new Date().toISOString() }));
  }

  /** "Forgot MPIN?": reset it with the account password. Also clears an MPIN lock. */
  protected async forgotPin(): Promise<void> {
    this.pinOpen.set(false);
    try {
      await this.auth.resetPin();
    } catch {
      return;
    }
    this.sec.update((s) => ({ ...s, pinChangedAt: new Date().toISOString() }));
  }

  // ── Password (http mode) ──
  protected openPassword(): void {
    this.pwCurrent.set('');
    this.pwNew.set('');
    this.pwConfirm.set('');
    this.pwShow.set(false);
    this.pwErrors.set({});
    this.pwOpen.set(true);
    setTimeout(() => document.getElementById('pw-current')?.focus(), 80);
  }

  protected setPw(sig: { set(v: string): void }, e: Event): void {
    sig.set((e.target as HTMLInputElement).value);
    this.pwErrors.set({});
  }

  protected async savePassword(): Promise<void> {
    if (this.pwBusy()) return;
    const current = this.pwCurrent();
    const next = this.pwNew();
    const errors: PasswordErrors = {};
    if (!current) errors.current = 'Enter your current password.';
    if (next.length < 8) errors.next = 'Use at least 8 characters.';
    else if (next === current) errors.next = 'Choose a password different from your current one.';
    if (!errors.next && this.pwConfirm() !== next) errors.confirm = 'The passwords don’t match.';
    if (Object.keys(errors).length) {
      this.pwErrors.set(errors);
      return;
    }
    this.pwBusy.set(true);
    try {
      await this.auth.changePassword(current, next);
    } catch (e) {
      const err = e as Error;
      const code = err instanceof BankingError ? err.code : undefined;
      if (code === 'PASSWORD_INVALID') this.pwErrors.set({ current: err.message });
      else if (code === 'VALIDATION_FAILED') this.pwErrors.set({ next: (err as BankingError).details.fields?.['newPassword'] ?? err.message });
      else this.pwErrors.set({ form: err.message });
      return;
    } finally {
      this.pwBusy.set(false);
    }
    this.pwOpen.set(false);
    this.toast.success('Password changed', 'Your other devices were signed out.');
    void this.store.notify({ kind: 'security', title: 'Password changed', body: 'Your other devices were signed out.', link: '/app/settings?section=security' });
    void this.loadDevices();
  }

  // ── Devices ──
  protected async loadDevices(): Promise<void> {
    if (!this.remote) return;
    this.devicesError.set('');
    try {
      this.remoteDevices.set((await this.auth.listSessions()).map(toDevice));
    } catch (e) {
      this.devicesError.set((e as Error).message);
    }
  }

  protected setTwoFactor(on: boolean, input?: HTMLInputElement): void {
    if (!on) {
      if (input) input.checked = true;
      this.twoFaOffOpen.set(true);
      return;
    }
    this.sec.update((s) => ({ ...s, twoFactor: true }));
    this.toast.success('Two-step verification on', 'We’ll ask for a one-time code on new devices.');
    void this.store.notify({ kind: 'security', title: 'Two-step verification turned on', body: 'New devices now need a one-time code to sign in.', link: '/app/settings?section=security' });
  }

  protected confirmTwoFaOff(): void {
    this.twoFaOffOpen.set(false);
    this.sec.update((s) => ({ ...s, twoFactor: false }));
    this.toast.warning('Two-step verification off', 'Your account is less protected. Turn it back on any time.');
    void this.store.notify({ kind: 'security', title: 'Two-step verification turned off', body: 'If you didn’t do this, turn it back on and change your password.', link: '/app/settings?section=security' });
  }

  protected setBiometric(on: boolean): void {
    this.sec.update((s) => ({ ...s, biometric: on }));
    this.toast.success(on ? 'Biometric login on' : 'Biometric login off', on ? 'Use your fingerprint or face to sign in on this device.' : undefined);
    void this.store.notify({ kind: 'security', title: `Biometric login ${on ? 'enabled' : 'disabled'}`, body: `Changed on ${this.devices().find((d) => d.current)?.name ?? 'this device'}.`, link: '/app/settings?section=security' });
  }

  protected setLoginAlerts(on: boolean): void {
    this.sec.update((s) => ({ ...s, loginAlerts: on }));
    this.toast.success(on ? 'Login alerts on' : 'Login alerts off');
  }

  protected async signOutDevice(d: Device): Promise<void> {
    if (this.remote) {
      try {
        await this.auth.revokeSession(d);
      } catch (e) {
        if (e instanceof BankingError && e.code === 'NOT_FOUND') {
          // Already signed out (expired, or ended elsewhere): just show the fresh list.
          void this.loadDevices();
          return;
        }
        this.toast.error('Could not sign out that device', (e as Error).message);
        return;
      }
      if (d.current) return; // This browser: already signed out and on the login page.
      this.remoteDevices.update((l) => l && l.filter((x) => x.id !== d.id));
    } else {
      this.sec.update((s) => ({ ...s, devices: s.devices.filter((x) => x.id !== d.id) }));
    }
    this.toast.success('Signed out', `${d.name} can no longer access your account.`);
    void this.store.notify({ kind: 'security', title: 'Device signed out', body: `${d.name} (${d.place}) was signed out from Settings.`, link: '/app/settings?section=security' });
  }

  protected async signOutOthers(): Promise<void> {
    const n = this.otherDevices().length;
    this.signOutAllOpen.set(false);
    if (this.remote) {
      try {
        await this.auth.revokeOtherSessions();
      } catch (e) {
        this.toast.error('Could not sign out the other devices', (e as Error).message);
        return;
      }
      this.remoteDevices.update((l) => l && l.filter((x) => x.current));
    } else {
      this.sec.update((s) => ({ ...s, devices: s.devices.filter((x) => x.current) }));
    }
    this.toast.success(`Signed out of ${n} ${n === 1 ? 'device' : 'devices'}`, 'Only this browser is signed in now.');
    void this.store.notify({ kind: 'security', title: 'Signed out everywhere else', body: `${n} other ${n === 1 ? 'device was' : 'devices were'} signed out.`, link: '/app/settings?section=security' });
  }

  // ── Privacy ──
  protected setPrivacy(on: boolean): void {
    this.store.privacy.set(on);
    this.toast.success(on ? 'Privacy mode on' : 'Privacy mode off', on ? 'Balances and amounts are blurred across the app.' : 'Amounts are visible again.');
  }

  protected downloadData(): void {
    const data = {
      exportedAt: new Date().toISOString(),
      note: 'NexaBank demo export. All data is fictional and stored only in this browser.',
      profile: this.store.profile(),
      accounts: this.store.accounts(),
      transactions: this.store.transactions(),
      payees: this.store.payees(),
      cards: this.store.cards(),
      billers: this.store.billers(),
      goals: this.store.goals(),
      budgets: this.store.budgets(),
      notifications: this.store.notifications(),
      settings: { theme: this.theme.preference(), language: this.i18n.lang(), notifications: this.notif(), security: { ...this.sec(), pin: undefined } },
    };
    const blob = new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = Object.assign(document.createElement('a'), { href: url, download: `nexabank-my-data-${new Date().toISOString().slice(0, 10)}.json` });
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    this.toast.success('Your data is downloading', `${this.store.transactions().length} transactions and your settings, as JSON.`);
  }

  protected clearChat(): void {
    this.storage.remove('assistant:chat');
    this.hasChat.set(false);
    this.toast.success('Nexa AI history cleared', 'Your next chat starts fresh.');
  }

  // ── Demo & onboarding ──
  protected replayWelcome(): void {
    this.onboarding.state.update((s) => ({ ...s, welcomeDone: false }));
    this.onboarding.welcomeOpen.set(true);
  }

  protected restartTour(): void {
    this.toast.info('Starting the tour', 'Taking you to the dashboard…');
    void this.onboarding.startTour();
  }

  protected resetChecklist(): void {
    this.onboarding.state.update((s) => ({ ...s, checklist: {}, checklistDismissed: false }));
    this.toast.success('Checklist reset', 'It’s back on your dashboard.', { label: 'Open dashboard', run: () => this.router.navigateByUrl('/app/dashboard') });
  }

  protected resetDemo(): void {
    this.resetting.set(true);
    DEMO_DATA_KEYS.forEach((k) => this.storage.remove(k));
    // The mock API keeps its database in memory, so reload to start from the fresh seed.
    // Navigate through the router (works with any base href or hash routing), then reload.
    setTimeout(() => void this.router.navigateByUrl('/app/dashboard').then(() => location.reload()), 700);
  }

  protected logout(): void {
    this.logoutOpen.set(false);
    this.auth.logout();
  }

  protected deviceIcon(d: Device): string {
    return d.kind === 'smartphone' ? 'smartphone' : 'laptop';
  }
}
