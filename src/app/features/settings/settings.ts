import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, ElementRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { UserProfile } from '../../core/models/banking.models';
import { AuthService, DEMO_CREDENTIALS } from '../../core/services/auth.service';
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
  /** Demo only: a changed MPIN is stored here; AuthService.checkPin reads it for cards, transfers and UPI. */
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

  protected readonly sections = SECTIONS;
  protected readonly section = signal<SectionId>('profile');
  protected readonly current = computed(() => SECTIONS.find((s) => s.id === this.section())!);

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
    return {
      firstName: !d.firstName.trim() ? 'Enter your first name.' : /^[A-Za-z][A-Za-z .'-]{0,39}$/.test(d.firstName.trim()) ? '' : 'Use letters only.',
      lastName: !d.lastName.trim() ? 'Enter your last name.' : /^[A-Za-z][A-Za-z .'-]{0,39}$/.test(d.lastName.trim()) ? '' : 'Use letters only.',
      email: /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/.test(d.email.trim()) ? '' : 'Enter a valid email address.',
      phone: /^[6-9]\d{9}$/.test(d.phone) ? '' : 'Enter a valid 10-digit Indian mobile number.',
      address: d.address.trim().length >= 8 ? '' : 'Enter your full address.',
      city: d.city.trim().length >= 3 ? '' : 'Enter your city, state and PIN code.',
    };
  });
  protected readonly valid = computed(() => Object.values(this.errors()).every((e) => !e));
  protected readonly dirty = computed(() => {
    const p = this.profile();
    const d = this.draft();
    if (!p) return false;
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
  protected readonly otherDevices = computed(() => this.sec().devices.filter((d) => !d.current));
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
  private readonly pad = viewChild(PinPad);
  private readonly padEl = viewChild(PinPad, { read: ElementRef });
  protected readonly demoPin = DEMO_CREDENTIALS.pin;

  protected readonly twoFaOffOpen = signal(false);
  protected readonly signOutAllOpen = signal(false);

  // ── Privacy & data ──
  protected readonly hasChat = signal(this.storage.get<unknown[]>('assistant:chat', []).length > 0);
  protected readonly resetOpen = signal(false);
  protected readonly resetting = signal(false);
  protected readonly logoutOpen = signal(false);
  protected readonly checklistTotal = CHECKLIST.length;

  constructor() {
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
    this.draft.set({ firstName: p.firstName, lastName: p.lastName, email: p.email, phone: digitsOf(p.phone), address: p.address, city: p.city });
    this.touched.set(false);
  }

  protected startEdit(): void {
    const p = this.profile();
    if (p) this.resetDraft(p);
    this.editing.set(true);
    setTimeout(() => document.getElementById('pf-first')?.focus(), 50);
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
    const contactChanged = p.email !== d.email.trim() || digitsOf(p.phone) !== d.phone;
    this.saving.set(true);
    try {
      await this.store.updateProfile({
        ...p,
        firstName: d.firstName.trim(),
        lastName: d.lastName.trim(),
        email: d.email.trim(),
        phone: formatPhone(d.phone),
        address: d.address.trim(),
        city: d.city.trim(),
      });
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
    this.pinOpen.set(true);
  }

  protected onPin(pin: string): void {
    const step = this.pinStep();
    const currentPin = this.sec().pin ?? DEMO_CREDENTIALS.pin;
    if (step === 'old') {
      if (pin !== currentPin) {
        const tries = this.pinAttempts() + 1;
        this.pinAttempts.set(tries);
        this.pad()?.reject();
        if (tries >= 3) {
          this.pinOpen.set(false);
          this.toast.error('Too many wrong attempts', 'For your safety, try again in a little while.');
        } else {
          this.pinError.set(`That’s not your current MPIN. ${3 - tries} ${3 - tries === 1 ? 'try' : 'tries'} left.`);
        }
        return;
      }
      this.pinError.set('');
      this.pinStep.set('new');
    } else if (step === 'new') {
      const weak = /^(\d)\1{3}$/.test(pin) || '0123456789'.includes(pin) || '9876543210'.includes(pin);
      if (pin === currentPin) {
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
      this.sec.update((s) => ({ ...s, pin, pinChangedAt: new Date().toISOString() }));
      this.pinError.set('');
      this.pinStep.set('done');
      this.toast.success('MPIN changed', 'Use your new MPIN next time you sign in.');
      void this.store.notify({ kind: 'security', title: 'MPIN changed', body: 'Your NexaBank MPIN was changed from Settings. If this wasn’t you, block your account now.', link: '/app/settings?section=security' });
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
    void this.store.notify({ kind: 'security', title: `Biometric login ${on ? 'enabled' : 'disabled'}`, body: `Changed on ${this.sec().devices.find((d) => d.current)?.name ?? 'this device'}.`, link: '/app/settings?section=security' });
  }

  protected setLoginAlerts(on: boolean): void {
    this.sec.update((s) => ({ ...s, loginAlerts: on }));
    this.toast.success(on ? 'Login alerts on' : 'Login alerts off');
  }

  protected signOutDevice(d: Device): void {
    this.sec.update((s) => ({ ...s, devices: s.devices.filter((x) => x.id !== d.id) }));
    this.toast.success('Signed out', `${d.name} can no longer access your account.`);
    void this.store.notify({ kind: 'security', title: 'Device signed out', body: `${d.name} (${d.place}) was signed out from Settings.`, link: '/app/settings?section=security' });
  }

  protected signOutOthers(): void {
    const n = this.otherDevices().length;
    this.signOutAllOpen.set(false);
    this.sec.update((s) => ({ ...s, devices: s.devices.filter((x) => x.current) }));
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
