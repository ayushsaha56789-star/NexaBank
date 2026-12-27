import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { BankingError } from '../../core/api/banking.api';
import { IFSC_BANKS } from '../../core/data/mock-data';
import { Payee, Transaction, TransferRequest } from '../../core/models/banking.models';
import { AuthService, PinCheck } from '../../core/services/auth.service';
import { BankStore } from '../../core/services/bank.store';
import { ToastService } from '../../core/services/toast.service';
import { TooltipDirective } from '../../shared/directives/tooltip.directive';
import { AgoPipe, MaskPipe, formatINR } from '../../shared/pipes/inr.pipe';
import { Avatar } from '../../shared/ui/avatar';
import { ForgotMpin, MPIN_LOCKED_HINT } from '../../shared/ui/forgot-mpin';
import { Icon } from '../../shared/ui/icon';
import { Modal } from '../../shared/ui/modal';
import { Money } from '../../shared/ui/money';
import { PinPad } from '../../shared/ui/pin-pad';
import { SuccessReceipt } from '../../shared/ui/success-receipt';
import { TxnDetail } from '../../shared/ui/txn-detail';
import { ReceiptRow, downloadReceipt } from '../../shared/utils/files';

type Mode = TransferRequest['mode'];
type BankMode = Exclude<Mode, 'UPI'>;
type Step = 0 | 1 | 2 | 3 | 4;

interface ModeInfo {
  id: BankMode;
  name: string;
  speed: string;
  timing: string;
  min: number;
  max: number;
  icon: string;
}

export const MODES: ModeInfo[] = [
  { id: 'IMPS', name: 'IMPS', speed: 'Instant', timing: '24×7, including holidays', min: 1, max: 500000, icon: 'zap' },
  { id: 'NEFT', name: 'NEFT', speed: 'Within 30 minutes', timing: '24×7 in half-hourly batches', min: 1, max: 10_000_000, icon: 'clock' },
  { id: 'RTGS', name: 'RTGS', speed: 'Real time', timing: '24×7, for ₹2 lakh and above', min: 200000, max: 10_000_000, icon: 'landmark' },
];

/** New payees can receive a limited amount in their first 24 hours (cooling period). */
const NEW_PAYEE_LIMIT = 50000;
const IFSC_RE = /^[A-Z]{4}0[A-Z0-9]{6}$/;

@Component({
  selector: 'nx-transfers',
  imports: [RouterLink, DatePipe, Icon, Money, Modal, Avatar, PinPad, ForgotMpin, SuccessReceipt, TxnDetail, TooltipDirective, MaskPipe, AgoPipe],
  templateUrl: './transfers.html',
  styleUrl: './transfers.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class TransfersPage {
  protected readonly store = inject(BankStore);
  private readonly toast = inject(ToastService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  protected readonly modes = MODES;
  private readonly auth = inject(AuthService);
  /** The PIN shown in the demo hint: 1234, or a pointer to the one set in Settings. */
  protected get demoPin(): string {
    return this.auth.pinHint();
  }
  protected readonly stepNames = ['Recipient', 'Amount', 'Review', 'Verify', 'Done'];
  private readonly pad = viewChild(PinPad);

  protected readonly step = signal<Step>(0);

  // ── Step 1: recipient ──
  protected readonly search = signal('');
  protected readonly payee = signal<Payee | null>(null);
  /** Payees added in this session are in their 24-hour cooling period. */
  private readonly newPayees = signal<Set<string>>(new Set());
  protected readonly favourites = computed(() => this.store.payees().filter((p) => p.favourite));
  protected readonly payeeList = computed(() => {
    const q = this.search().trim().toLowerCase();
    const list = this.store.payees().filter(
      (p) => !q || p.name.toLowerCase().includes(q) || (p.nickname ?? '').toLowerCase().includes(q) || p.bank.toLowerCase().includes(q) || p.accountNumber.includes(q),
    );
    return list.sort((a, b) => (b.lastPaid ?? '').localeCompare(a.lastPaid ?? ''));
  });
  protected readonly isNewPayee = computed(() => !!this.payee() && this.newPayees().has(this.payee()!.id));

  // ── Step 2: amount & mode ──
  protected readonly fromId = signal('');
  protected readonly from = computed(() => this.store.accountById(this.fromId()) ?? this.store.primaryAccount());
  protected readonly amount = signal<number | null>(null);
  protected readonly mode = signal<BankMode>('IMPS');
  protected readonly note = signal('');
  protected readonly touched = signal(false);
  protected readonly quick = [500, 2000, 5000, 10000];

  protected readonly modeInfo = computed(() => MODES.find((m) => m.id === this.mode())!);

  protected modeAllowed(m: ModeInfo): boolean {
    const a = this.amount() ?? 0;
    return !a || (a >= m.min && a <= m.max);
  }

  protected readonly amountError = computed(() => {
    const a = this.amount() ?? 0;
    const acc = this.from();
    if (a <= 0) return 'Enter an amount greater than zero.';
    if (acc && a > acc.balance) return `Insufficient balance in ${acc.name}. Available: ${formatINR(acc.balance)}.`;
    if (this.isNewPayee() && a > NEW_PAYEE_LIMIT) return `New payees can receive up to ${formatINR(NEW_PAYEE_LIMIT, { decimals: false })} in the first 24 hours.`;
    const m = this.modeInfo();
    if (a < m.min) return `${m.name} needs a minimum of ${formatINR(m.min, { decimals: false })}. Choose IMPS or NEFT.`;
    if (a > m.max) return `${m.name} allows up to ${formatINR(m.max, { decimals: false })} per transfer. Choose NEFT or RTGS.`;
    return '';
  });

  protected readonly eta = computed(() => {
    const m = this.mode();
    if (m === 'NEFT') {
      const d = new Date();
      d.setMinutes(d.getMinutes() < 30 ? 30 : 60, 0, 0);
      return `By ${d.toLocaleTimeString('en-IN', { hour: 'numeric', minute: '2-digit' })} (next NEFT batch)`;
    }
    return 'Instantly';
  });

  // ── Step 4: authenticate ──
  protected readonly verifying = signal(false);
  protected readonly attempts = signal(0);
  protected readonly authError = signal('');
  /** Http mode: the server locked the MPIN; the PIN step offers "Reset your MPIN". */
  protected readonly pinLocked = signal(false);
  protected readonly submitError = signal('');

  // ── Step 5: done ──
  protected readonly result = signal<Transaction | null>(null);
  protected readonly receiptRows = computed<ReceiptRow[]>(() => {
    const p = this.payee();
    const t = this.result();
    const acc = t ? this.store.accountById(t.accountId) : undefined;
    if (!p || !t) return [];
    return [
      { label: 'To', value: `${p.name} · ${p.bank}` },
      { label: 'Account', value: `••••${p.accountNumber.slice(-4)} · ${p.ifsc}` },
      ...(acc ? [{ label: 'From', value: `${acc.name} ••••${acc.number.slice(-4)}` }] : []),
      { label: 'Mode', value: `${t.mode} · ${this.mode() === 'NEFT' ? 'Settles in next batch' : 'Instant'}` },
      ...(t.note ? [{ label: 'Note', value: t.note }] : []),
    ];
  });

  // ── Side panel ──
  protected readonly recent = computed(() =>
    this.store
      .transactions()
      .filter((t) => t.category === 'transfers' && t.type === 'debit')
      .slice(0, 5),
  );
  protected readonly detailOpen = signal(false);
  protected readonly selectedTxn = signal<Transaction | null>(null);

  // ── Add payee ──
  protected readonly addOpen = signal(false);
  protected readonly np = signal({ name: '', account: '', confirm: '', ifsc: '', nickname: '', favourite: false });
  protected readonly npTouched = signal(false);
  protected readonly npBusy = signal(false);
  /** Http mode: what the server said when it refused the payee (e.g. PAYEE_LIMIT, 5 new payees in 24h). */
  protected readonly npError = signal('');
  protected readonly ifscBank = computed(() => {
    const ifsc = this.np().ifsc;
    if (!IFSC_RE.test(ifsc)) return null;
    return IFSC_BANKS[ifsc.slice(0, 4)] ?? '';
  });
  protected readonly npErrors = computed(() => {
    const v = this.np();
    return {
      name: v.name.trim().length < 3 ? 'Enter the name as per bank records.' : '',
      account: !/^\d{9,18}$/.test(v.account) ? 'Account numbers have 9–18 digits.' : '',
      confirm: v.confirm !== v.account ? 'Account numbers do not match.' : '',
      ifsc: !IFSC_RE.test(v.ifsc) ? 'IFSC has 11 characters, like HDFC0000000.' : this.ifscBank() === '' ? 'We could not find this bank. Check the IFSC.' : '',
    };
  });
  protected readonly npValid = computed(() => Object.values(this.npErrors()).every((e) => !e));

  constructor() {
    effect(() => {
      if (!this.store.ready()) return;
      untracked(() => {
        if (!this.fromId()) this.fromId.set(this.store.primaryAccount()?.id ?? '');
        const params = this.route.snapshot.queryParamMap;
        const amount = Number(params.get('amount'));
        if (amount > 0) this.amount.set(amount);
        const p = this.store.payees().find((x) => x.id === params.get('payee'));
        if (p) this.pick(p);
        if (params.keys.length) this.router.navigate([], { relativeTo: this.route, queryParams: {}, replaceUrl: true });
      });
    });
  }

  // ── Navigation ──
  protected go(s: Step): void {
    if (s < this.step() && this.step() < 4) this.step.set(s);
  }

  protected pick(p: Payee): void {
    this.payee.set(p);
    this.step.set(1);
    this.suggestMode();
  }

  protected continueToReview(): void {
    this.touched.set(true);
    if (this.amountError()) return;
    this.step.set(2);
  }

  protected toVerify(): void {
    this.authError.set('');
    this.submitError.set('');
    this.attempts.set(0);
    this.pinLocked.set(false);
    this.step.set(3);
    setTimeout(() => (document.querySelector('nx-pin-pad') as HTMLElement | null)?.focus(), 60);
  }

  protected async onPin(pin: string): Promise<void> {
    let check: PinCheck;
    try {
      check = await this.auth.verifyPin(pin, 'PAYMENT');
    } catch (e) {
      this.pad()?.reject();
      if (e instanceof BankingError && e.code === 'MPIN_LOCKED') this.pinLocked.set(true);
      this.authError.set((e as Error).message);
      return;
    }
    if (!check.ok) {
      this.attempts.update((n) => n + 1);
      const left = check.attemptsLeft ?? 3 - this.attempts();
      this.pad()?.reject();
      if (left <= 0 && this.auth.remote) {
        // The server has locked the MPIN; starting again would not help, resetting it does.
        this.pinLocked.set(true);
        this.authError.set(MPIN_LOCKED_HINT);
        return;
      }
      if (left <= 0) {
        this.authError.set('');
        this.step.set(2);
        this.toast.error('Too many wrong attempts', 'For your security, start verification again.');
        return;
      }
      this.authError.set(`Incorrect PIN. ${left} ${left === 1 ? 'attempt' : 'attempts'} left.`);
      return;
    }
    this.authError.set('');
    this.verifying.set(true);
    try {
      const t = await this.store.transfer({
        fromAccountId: this.from()!.id,
        payee: this.payee()!,
        amount: this.amount()!,
        mode: this.mode(),
        note: this.note().trim() || undefined,
      });
      this.result.set(t);
      this.step.set(4);
    } catch (e) {
      this.submitError.set(e instanceof Error ? e.message : 'The transfer could not be completed.');
      this.step.set(2);
    } finally {
      this.verifying.set(false);
    }
  }

  protected restart(): void {
    this.payee.set(null);
    this.amount.set(null);
    this.note.set('');
    this.touched.set(false);
    this.result.set(null);
    this.submitError.set('');
    this.mode.set('IMPS');
    this.step.set(0);
  }

  // ── Step 2 helpers ──
  protected setAmount(e: Event): void {
    const raw = (e.target as HTMLInputElement).value.replace(/[^\d.]/g, '');
    this.amount.set(raw ? Math.round(Number(raw) * 100) / 100 : null);
    this.suggestMode();
  }

  protected setQuick(v: number): void {
    this.amount.set(v);
    this.suggestMode();
  }

  /** Keep the chosen mode valid as the amount changes. */
  private suggestMode(): void {
    const a = this.amount() ?? 0;
    if (!a) return;
    if (a >= 200000 && this.mode() === 'IMPS' && a > 500000) this.mode.set('RTGS');
    else if (a < 200000 && this.mode() === 'RTGS') this.mode.set('IMPS');
    else if (a > 500000 && this.mode() === 'IMPS') this.mode.set('NEFT');
  }

  protected setNote(e: Event): void {
    this.note.set((e.target as HTMLInputElement).value.slice(0, 50));
  }

  // ── Step 5 ──
  protected downloadReceipt(): void {
    const t = this.result();
    if (!t) return;
    downloadReceipt({
      title: `Sent to ${this.payee()?.name}`,
      amount: t.amount,
      direction: 'debit',
      status: t.status,
      reference: t.reference,
      date: t.date,
      rows: this.receiptRows(),
    });
    this.toast.success('Receipt downloaded', 'Open it and press Ctrl + P to save as PDF.');
  }

  protected viewInAccounts(): void {
    const t = this.result();
    if (t) this.router.navigate(['/app/accounts'], { queryParams: { txn: t.id } });
  }

  // ── Side panel ──
  protected openTxn(t: Transaction): void {
    this.selectedTxn.set(t);
    this.detailOpen.set(true);
  }

  protected async toggleFavourite(p: Payee, e: Event): Promise<void> {
    e.stopPropagation();
    try {
      await this.store.savePayee({ ...p, favourite: !p.favourite });
      this.toast.success(p.favourite ? 'Removed from favourites' : 'Added to favourites', p.name);
    } catch (err) {
      this.toast.error('Could not update favourites', err instanceof BankingError ? err.message : 'Please try again.');
    }
  }

  // ── Add payee ──
  protected openAddPayee(): void {
    this.np.set({ name: '', account: '', confirm: '', ifsc: '', nickname: '', favourite: false });
    this.npTouched.set(false);
    this.npError.set('');
    this.addOpen.set(true);
  }

  protected setNp(key: 'name' | 'account' | 'confirm' | 'ifsc' | 'nickname', e: Event): void {
    let v = (e.target as HTMLInputElement).value;
    if (key === 'account' || key === 'confirm') v = v.replace(/\D/g, '').slice(0, 18);
    if (key === 'ifsc') v = v.toUpperCase().replace(/[^A-Z0-9]/g, '').slice(0, 11);
    this.np.update((x) => ({ ...x, [key]: v }));
    (e.target as HTMLInputElement).value = v;
  }

  protected toggleNpFav(): void {
    this.np.update((x) => ({ ...x, favourite: !x.favourite }));
  }

  protected async savePayee(): Promise<void> {
    this.npTouched.set(true);
    if (!this.npValid()) return;
    const v = this.np();
    this.npBusy.set(true);
    this.npError.set('');
    try {
      const p = await this.store.savePayee({
        id: 'p-' + Date.now().toString(36),
        name: v.name.trim(),
        nickname: v.nickname.trim() || undefined,
        bank: this.ifscBank() || 'Bank',
        accountNumber: v.account,
        ifsc: v.ifsc,
        favourite: v.favourite,
      });
      this.newPayees.update((s) => new Set(s).add(p.id));
      this.addOpen.set(false);
      this.toast.success('Payee added', `${p.name} can receive up to ${formatINR(NEW_PAYEE_LIMIT, { decimals: false })} in the first 24 hours.`);
      void this.store.notify({ kind: 'security', title: 'New payee added', body: `${p.name} · ${p.bank} ••••${p.accountNumber.slice(-4)}`, link: '/app/transfers' });
      this.pick(p);
    } catch (e) {
      // This form has no server field names to highlight, so show the field messages themselves.
      const fields = e instanceof BankingError ? Object.values(e.details.fields ?? {}) : [];
      this.npError.set(fields.length ? fields.join(' ') : e instanceof BankingError ? e.message : 'We could not save this payee. Please try again.');
    } finally {
      this.npBusy.set(false);
    }
  }
}
