import { ChangeDetectionStrategy, Component, DestroyRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { API_CONFIG } from '../../core/api/api.config';
import { BankingError } from '../../core/api/banking.api';
import { Payee, Transaction, UpiContact } from '../../core/models/banking.models';
import { AuthService, PinCheck } from '../../core/services/auth.service';
import { BankStore } from '../../core/services/bank.store';
import { StorageService } from '../../core/services/storage.service';
import { ToastService } from '../../core/services/toast.service';
import { TooltipDirective } from '../../shared/directives/tooltip.directive';
import { AgoPipe, InrPipe, MaskPipe, formatINR } from '../../shared/pipes/inr.pipe';
import { Avatar } from '../../shared/ui/avatar';
import { ForgotMpin, MPIN_LOCKED_HINT } from '../../shared/ui/forgot-mpin';
import { Icon } from '../../shared/ui/icon';
import { Modal } from '../../shared/ui/modal';
import { Money } from '../../shared/ui/money';
import { PinPad } from '../../shared/ui/pin-pad';
import { SuccessReceipt } from '../../shared/ui/success-receipt';
import { TxnDetail } from '../../shared/ui/txn-detail';
import { ReceiptRow, copyText, downloadReceipt, makeRef } from '../../shared/utils/files';

/** UPI rules for the demo. Mirrors NPCI-style limits; the backend would enforce these. */
const PER_TXN_LIMIT = 100_000;
const DAILY_LIMIT = 100_000;
const LITE_WALLET_MAX = 5_000;
const LITE_PIN_FREE = 500;
const UPI_ID_RE = /^[\w.\-]{2,}@[a-z]{2,}$/i;

/** A fictional merchant the mock scanner "detects". */
const SCANNED_MERCHANTS = [
  { name: 'Kesar Chai Corner', upiId: 'kesarchai@nexa', hue: 28 },
  { name: 'Green Basket Organics', upiId: 'greenbasket.store@nexa', hue: 150 },
  { name: 'Mehta Medicals', upiId: 'mehtamedicals@nexa', hue: 200 },
];

interface Recipient {
  id: string;
  name: string;
  upiId: string;
  hue: number | null;
  merchant?: boolean;
}

interface LiteEntry {
  id: string;
  title: string;
  amount: number;
  type: 'debit' | 'credit';
  date: string;
}

interface MoneyRequest {
  id: string;
  name: string;
  upiId: string;
  hue: number | null;
  amount: number;
  note: string;
  date: string;
}

type FlowKind = 'pay' | 'topup';
type Step = 'amount' | 'pin' | 'done';

@Component({
  selector: 'nx-upi',
  imports: [Icon, Money, Avatar, Modal, PinPad, ForgotMpin, SuccessReceipt, TxnDetail, TooltipDirective, AgoPipe, MaskPipe, InrPipe, RouterLink],
  templateUrl: './upi.html',
  styleUrl: './upi.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class UpiPage {
  protected readonly store = inject(BankStore);
  private readonly toast = inject(ToastService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly storage = inject(StorageService);

  private readonly auth = inject(AuthService);
  /** The PIN shown in the demo hint: 1234, or a pointer to the one set in Settings. */
  protected get demoPin(): string {
    return this.auth.pinHint();
  }
  protected readonly quickAmounts = [100, 200, 500, 1000, 2000];
  protected readonly topupAmounts = [500, 1000, 2000];
  protected readonly limits = { perTxn: PER_TXN_LIMIT, daily: DAILY_LIMIT, liteMax: LITE_WALLET_MAX, litePinFree: LITE_PIN_FREE };

  /**
   * UPI Lite is a wallet kept in this browser, so it exists in the demo (mock mode) only.
   * With the real backend, money can't sit outside the ledger, and UPI to your own ID is refused.
   */
  protected readonly liteOn = inject(API_CONFIG).mode !== 'http';

  // ── Persisted demo state ──
  protected readonly liteBalance = this.storage.persisted<number>('upiLite', 0);
  protected readonly liteHistory = this.storage.persisted<LiteEntry[]>('upiLiteHistory', []);
  protected readonly requests = this.storage.persisted<MoneyRequest[]>('upiRequests', []);

  // ── My UPI ID / QR ──
  protected readonly upiId = computed(() => this.store.profile()?.upiId ?? 'you@nexa');
  protected readonly qr = computed(() => buildQr(this.upiId()));
  protected readonly qrOpen = signal(false);

  // ── Pay panel ──
  protected readonly payTab = signal<'contacts' | 'id'>('contacts');
  protected readonly contactQuery = signal('');
  protected readonly contacts = computed(() => {
    const q = this.contactQuery().trim().toLowerCase();
    const list = this.store.upiContacts();
    return q ? list.filter((c) => c.name.toLowerCase().includes(q) || c.upiId.toLowerCase().includes(q)) : list;
  });
  protected readonly vpa = signal('');
  protected readonly vpaTouched = signal(false);
  protected readonly vpaValid = computed(() => UPI_ID_RE.test(this.vpa().trim()));
  protected readonly verifying = signal(false);
  protected readonly verified = signal<Recipient | null>(null);

  // ── Activity / limits ──
  protected readonly upiTxns = computed(() => this.store.transactions().filter((t) => t.mode === 'UPI'));
  protected readonly recent = computed(() => this.upiTxns().slice(0, 7));
  protected readonly usedToday = computed(() => {
    const today = new Date().toDateString();
    return this.upiTxns()
      .filter((t) => t.type === 'debit' && t.status !== 'failed' && new Date(t.date).toDateString() === today)
      .reduce((s, t) => s + t.amount, 0);
  });
  protected readonly monthStats = computed(() => {
    const now = new Date();
    const mine = this.upiTxns().filter((t) => {
      const d = new Date(t.date);
      return d.getMonth() === now.getMonth() && d.getFullYear() === now.getFullYear() && t.status !== 'failed';
    });
    return {
      paid: mine.filter((t) => t.type === 'debit').reduce((s, t) => s + t.amount, 0),
      received: mine.filter((t) => t.type === 'credit').reduce((s, t) => s + t.amount, 0),
      count: mine.length,
    };
  });
  protected readonly dailyLeft = computed(() => Math.max(0, DAILY_LIMIT - this.usedToday()));
  protected readonly detailOpen = signal(false);
  protected readonly selected = signal<Transaction | null>(null);

  // ── Payment flow (pay someone / top up Lite) ──
  protected readonly flowOpen = signal(false);
  protected readonly flow = signal<FlowKind>('pay');
  protected readonly step = signal<Step>('amount');
  protected readonly recipient = signal<Recipient | null>(null);
  protected readonly amountText = signal('');
  protected readonly amount = computed(() => {
    const n = Number(this.amountText().replace(/[^\d.]/g, ''));
    return Number.isFinite(n) ? Math.round(n * 100) / 100 : 0;
  });
  protected readonly note = signal('');
  protected readonly source = signal<string>('');
  protected readonly busy = signal(false);
  protected readonly flowError = signal('');
  protected readonly pinError = signal('');
  /** Http mode: the server locked the MPIN; the PIN step offers "Reset your MPIN". */
  protected readonly pinLocked = signal(false);
  protected readonly pinTries = signal(0);
  protected readonly result = signal<{ reference: string; rows: ReceiptRow[]; title: string; amount: number; date: string } | null>(null);
  private readonly pad = viewChild<PinPad>('pad');

  protected readonly fromAccount = computed(() => this.store.accountById(this.source()) ?? this.store.primaryAccount());
  protected readonly liteEligible = computed(
    () => this.liteOn && this.flow() === 'pay' && this.amount() > 0 && this.amount() <= LITE_PIN_FREE && this.liteBalance() >= this.amount(),
  );
  protected readonly amountIssue = computed(() => {
    const a = this.amount();
    if (!this.amountText()) return '';
    if (a <= 0) return 'Enter an amount above ₹0.';
    if (this.flow() === 'topup') {
      if (this.liteBalance() + a > LITE_WALLET_MAX) return `UPI Lite can hold up to ${formatINR(LITE_WALLET_MAX)}. You can add ${formatINR(LITE_WALLET_MAX - this.liteBalance())} more.`;
    } else if (this.source() === 'lite') {
      if (a > LITE_PIN_FREE) return `UPI Lite payments are capped at ${formatINR(LITE_PIN_FREE)}.`;
      if (a > this.liteBalance()) return 'Not enough balance in UPI Lite. Top it up or pay from your bank account.';
      return '';
    }
    if (a > PER_TXN_LIMIT) return `UPI allows up to ${formatINR(PER_TXN_LIMIT)} per transaction.`;
    if (a > this.dailyLeft()) return `This exceeds today’s remaining UPI limit of ${formatINR(this.dailyLeft())}.`;
    const acct = this.fromAccount();
    if (acct && a > acct.balance) return `Insufficient balance in ${acct.name}.`;
    return '';
  });
  protected readonly canContinue = computed(() => this.amount() > 0 && !this.amountIssue() && !this.busy());

  // ── Request money ──
  protected readonly reqOpen = signal(false);
  protected readonly reqTo = signal<UpiContact | null>(null);
  protected readonly reqVpa = signal('');
  protected readonly reqAmount = signal('');
  protected readonly reqNote = signal('');
  protected readonly reqValid = computed(() => {
    const amt = Number(this.reqAmount());
    const who = this.reqTo() || UPI_ID_RE.test(this.reqVpa().trim());
    return !!who && amt > 0 && amt <= PER_TXN_LIMIT;
  });

  // ── Scanner ──
  protected readonly scanning = signal(false);
  protected readonly scanFound = signal<Recipient | null>(null);
  protected readonly torch = signal(false);
  private scanTimer?: ReturnType<typeof setTimeout>;
  private scanIdx = 0;

  constructor() {
    // Entry contracts: /app/upi?scan=1, /app/upi?to=<upiId>&amount=<n>
    const q = this.route.snapshot.queryParamMap;
    if (q.get('scan')) setTimeout(() => this.openScanner(), 250);
    const to = q.get('to');
    if (to && UPI_ID_RE.test(to)) {
      this.payTab.set('id');
      this.vpa.set(to);
    }
    if (q.keys.length) this.router.navigate([], { relativeTo: this.route, queryParams: {}, replaceUrl: true });

    // Default the "pay from" account once accounts arrive.
    effect(() => {
      const p = this.store.primaryAccount();
      if (p && !untracked(this.source)) this.source.set(p.id);
    });
    inject(DestroyRef).onDestroy(() => clearTimeout(this.scanTimer));
  }

  // ── My UPI ID ──
  protected async copyId(): Promise<void> {
    const ok = await copyText(this.upiId());
    ok ? this.toast.success('UPI ID copied', this.upiId()) : this.toast.error('Couldn’t copy', 'Your browser blocked clipboard access.');
  }

  protected async shareId(): Promise<void> {
    const text = `Pay me on NexaBank UPI: ${this.upiId()}`;
    if (navigator.share) {
      try {
        await navigator.share({ title: 'My UPI ID', text });
        return;
      } catch (e) {
        if ((e as DOMException)?.name === 'AbortError') return;
      }
    }
    await copyText(text);
    this.toast.success('Share text copied', 'Paste it in any chat to get paid.');
  }

  protected downloadQr(): void {
    const svg = qrSvg(this.qr(), this.store.fullName(), this.upiId());
    const url = URL.createObjectURL(new Blob([svg], { type: 'image/svg+xml' }));
    const a = Object.assign(document.createElement('a'), { href: url, download: `NexaBank-UPI-${this.upiId()}.svg` });
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    this.toast.success('QR downloaded', 'Print it or share it to receive payments.');
  }

  // ── Pick a recipient ──
  protected payContact(c: UpiContact): void {
    this.startPay({ id: `upi-${c.id}`, name: c.name, upiId: c.upiId, hue: c.hue });
  }

  protected onVpa(v: string): void {
    this.vpa.set(v.trim());
    this.verified.set(null);
  }

  protected verifyVpa(): void {
    this.vpaTouched.set(true);
    if (!this.vpaValid() || this.verifying()) return;
    const id = this.vpa().toLowerCase();
    if (id === this.upiId().toLowerCase()) {
      this.toast.info('That’s your own UPI ID', this.liteOn ? 'Use UPI Lite or Transfers to move money between your accounts.' : 'Use Transfers to move money between your accounts.');
      return;
    }
    this.verifying.set(true);
    setTimeout(() => {
      const known = this.store.upiContacts().find((c) => c.upiId.toLowerCase() === id);
      this.verified.set(
        known
          ? { id: `upi-${known.id}`, name: known.name, upiId: known.upiId, hue: known.hue }
          : { id: `upi-${id.replace(/[^a-z0-9]/g, '')}`, name: nameFromVpa(id), upiId: id, hue: hueFrom(id) },
      );
      this.verifying.set(false);
    }, 700);
  }

  protected payVerified(): void {
    const r = this.verified();
    if (r) this.startPay(r);
  }

  protected startPay(r: Recipient, amount?: number): void {
    this.flow.set('pay');
    this.recipient.set(r);
    this.resetFlow(amount);
    this.flowOpen.set(true);
  }

  protected startTopup(amount?: number): void {
    if (this.liteBalance() >= LITE_WALLET_MAX) {
      this.toast.info('UPI Lite is full', `It can hold up to ${formatINR(LITE_WALLET_MAX)}.`);
      return;
    }
    this.flow.set('topup');
    this.recipient.set({ id: 'upi-lite', name: 'UPI Lite', upiId: this.upiId(), hue: null });
    this.resetFlow(amount ?? Math.min(1000, LITE_WALLET_MAX - this.liteBalance()));
    this.flowOpen.set(true);
  }

  private resetFlow(amount?: number): void {
    this.step.set('amount');
    this.amountText.set(amount ? String(amount) : '');
    this.note.set('');
    this.flowError.set('');
    this.pinError.set('');
    this.pinTries.set(0);
    this.result.set(null);
    this.busy.set(false);
    const primary = this.store.primaryAccount()?.id ?? '';
    if (this.source() === 'lite' || !this.source()) this.source.set(primary);
  }

  protected onAmount(e: Event): void {
    const el = e.target as HTMLInputElement;
    const clean = el.value.replace(/[^\d.]/g, '').replace(/(\..*)\./g, '$1');
    const [i, d] = clean.split('.');
    const v = d !== undefined ? `${i.slice(0, 7)}.${d.slice(0, 2)}` : i.slice(0, 7);
    el.value = v;
    this.amountText.set(v);
    this.flowError.set('');
  }

  protected setQuick(n: number): void {
    this.amountText.set(String(n));
    this.flowError.set('');
  }

  protected toPin(): void {
    if (!this.canContinue()) return;
    // UPI Lite: small payments skip the PIN.
    if (this.source() === 'lite') {
      void this.payWithLite();
      return;
    }
    this.pinError.set('');
    this.pinLocked.set(false);
    this.step.set('pin');
    setTimeout(() => (document.querySelector('nx-pin-pad') as HTMLElement | null)?.focus(), 60);
  }

  protected async onPin(pin: string): Promise<void> {
    let check: PinCheck;
    try {
      check = await this.auth.verifyPin(pin, 'PAYMENT');
    } catch (e) {
      this.pad()?.reject();
      if (e instanceof BankingError && e.code === 'MPIN_LOCKED') this.pinLocked.set(true);
      this.pinError.set((e as Error).message);
      return;
    }
    if (!check.ok) {
      this.pinTries.update((n) => n + 1);
      const left = check.attemptsLeft ?? 3 - this.pinTries();
      this.pad()?.reject();
      if (left <= 0 && this.auth.remote) {
        // The server has locked the MPIN; keep the sheet open so it can be reset here.
        this.pinLocked.set(true);
        this.pinError.set(MPIN_LOCKED_HINT);
        return;
      }
      if (left <= 0) {
        this.pinError.set('');
        this.flowOpen.set(false);
        this.toast.error('UPI PIN locked for this payment', 'Too many wrong attempts. Please try again.');
        return;
      }
      this.pinError.set(`Incorrect UPI PIN. ${left} attempt${left === 1 ? '' : 's'} left.`);
      return;
    }
    this.pinError.set('');
    await this.execute();
  }

  private async execute(): Promise<void> {
    const r = this.recipient();
    const acct = this.fromAccount();
    if (!r || !acct) return;
    this.busy.set(true);
    const topup = this.flow() === 'topup';
    const payee: Payee = topup
      ? { id: 'upi-lite', name: 'UPI Lite', bank: 'NexaBank', accountNumber: '', ifsc: '', upiId: this.upiId() }
      : { id: r.id, name: r.name, bank: 'UPI', accountNumber: '', ifsc: '', upiId: r.upiId };
    try {
      const t = await this.store.transfer({
        fromAccountId: acct.id,
        payee,
        amount: this.amount(),
        mode: 'UPI',
        note: this.note().trim() || (topup ? 'UPI Lite top-up' : undefined),
      });
      if (topup) {
        this.liteBalance.update((b) => b + t.amount);
        this.logLite({ title: `Added from ${acct.name}`, amount: t.amount, type: 'credit' });
      }
      this.result.set({
        reference: t.reference,
        title: topup ? 'Added to UPI Lite' : `Paid to ${r.name}`,
        amount: t.amount,
        date: t.date,
        rows: [
          { label: topup ? 'To' : 'Paid to', value: topup ? 'UPI Lite wallet' : `${r.name} · ${r.upiId}` },
          { label: 'From', value: `${acct.name} ••••${acct.number.slice(-4)}` },
          ...(t.note ? [{ label: 'Note', value: t.note }] : []),
        ],
      });
      this.step.set('done');
    } catch (e) {
      this.flowError.set(e instanceof BankingError ? e.message : 'The payment couldn’t be completed. No money was debited.');
      this.step.set('amount');
    } finally {
      this.busy.set(false);
    }
  }

  private async payWithLite(): Promise<void> {
    const r = this.recipient();
    if (!r) return;
    this.busy.set(true);
    await new Promise((res) => setTimeout(res, 700));
    const amount = this.amount();
    const reference = makeRef('LITE');
    this.liteBalance.update((b) => Math.round((b - amount) * 100) / 100);
    this.logLite({ title: r.name, amount, type: 'debit' });
    void this.store.notify({ kind: 'debit', title: `₹${amount.toLocaleString('en-IN')} paid via UPI Lite`, body: `To ${r.name} · Ref ${reference}`, link: '/app/upi' });
    this.result.set({
      reference,
      title: `Paid to ${r.name}`,
      amount,
      date: new Date().toISOString(),
      rows: [
        { label: 'Paid to', value: `${r.name} · ${r.upiId}` },
        { label: 'From', value: 'UPI Lite (no PIN needed)' },
        ...(this.note().trim() ? [{ label: 'Note', value: this.note().trim() }] : []),
      ],
    });
    this.busy.set(false);
    this.step.set('done');
  }

  private logLite(e: Omit<LiteEntry, 'id' | 'date'>): void {
    this.liteHistory.update((l) => [{ ...e, id: makeRef('L'), date: new Date().toISOString() }, ...l].slice(0, 20));
  }

  protected backToAmount(): void {
    this.pad()?.clear();
    this.pinError.set('');
    this.step.set('amount');
  }

  protected receipt(): void {
    const r = this.result();
    if (!r) return;
    downloadReceipt({ title: r.title, amount: r.amount, direction: 'debit', status: 'success', reference: r.reference, date: r.date, rows: [{ label: 'Mode', value: 'UPI' }, ...r.rows] });
    this.toast.success('Receipt downloaded', 'Open it and press Ctrl + P to save as PDF.');
  }

  protected finish(): void {
    this.flowOpen.set(false);
    this.vpa.set('');
    this.verified.set(null);
    this.vpaTouched.set(false);
  }

  protected flowTitle = computed(() => {
    if (this.step() === 'done') return '';
    if (this.flow() === 'topup') return 'Add money to UPI Lite';
    return this.step() === 'pin' ? 'Enter UPI PIN' : `Pay ${this.recipient()?.name ?? ''}`;
  });
  protected flowSub = computed(() => {
    if (this.step() === 'done') return '';
    if (this.flow() === 'topup') return 'Instant, PIN-free payments up to ₹500';
    return this.recipient()?.upiId ?? '';
  });

  // ── Request money ──
  protected openRequest(c?: UpiContact): void {
    this.reqTo.set(c ?? null);
    this.reqVpa.set('');
    this.reqAmount.set('');
    this.reqNote.set('');
    this.reqOpen.set(true);
  }

  protected onReqAmount(e: Event): void {
    const el = e.target as HTMLInputElement;
    const v = el.value.replace(/[^0-9]/g, '').slice(0, 6);
    el.value = v;
    this.reqAmount.set(v);
  }

  protected sendRequest(): void {
    if (!this.reqValid()) return;
    const c = this.reqTo();
    const vpa = this.reqVpa().trim().toLowerCase();
    const name = c?.name ?? this.store.upiContacts().find((x) => x.upiId === vpa)?.name ?? nameFromVpa(vpa);
    const amount = Number(this.reqAmount());
    const req: MoneyRequest = {
      id: makeRef('REQ'),
      name,
      upiId: c?.upiId ?? vpa,
      hue: c?.hue ?? hueFrom(vpa),
      amount,
      note: this.reqNote().trim(),
      date: new Date().toISOString(),
    };
    this.requests.update((l) => [req, ...l].slice(0, 10));
    void this.store.notify({ kind: 'info', title: `Payment request sent to ${name}`, body: `₹${amount.toLocaleString('en-IN')}${req.note ? ' · ' + req.note : ''} · expires in 7 days`, link: '/app/upi' });
    this.toast.success(`Request sent to ${name}`, `${formatINR(amount)} · they’ll get a notification on their UPI app.`);
    this.reqOpen.set(false);
  }

  protected remind(r: MoneyRequest): void {
    this.toast.success(`Reminder sent to ${r.name}`, `${formatINR(r.amount)} request`);
  }

  protected cancelRequest(r: MoneyRequest): void {
    this.requests.update((l) => l.filter((x) => x.id !== r.id));
    this.toast.info('Request cancelled', `${r.name} won’t be asked to pay ${formatINR(r.amount)}.`);
  }

  // ── Scanner ──
  protected openScanner(): void {
    this.scanFound.set(null);
    this.torch.set(false);
    this.scanning.set(true);
    clearTimeout(this.scanTimer);
    this.scanTimer = setTimeout(() => this.detect(), 2200);
  }

  protected detect(): void {
    clearTimeout(this.scanTimer);
    if (!this.scanning() || this.scanFound()) return;
    const m = SCANNED_MERCHANTS[this.scanIdx++ % SCANNED_MERCHANTS.length];
    this.scanFound.set({ id: `upi-${m.upiId.replace(/[^a-z0-9]/g, '')}`, name: m.name, upiId: m.upiId, hue: m.hue, merchant: true });
    this.scanTimer = setTimeout(() => this.useScanned(), 900);
  }

  protected useScanned(): void {
    clearTimeout(this.scanTimer);
    const r = this.scanFound();
    this.scanning.set(false);
    if (r) this.startPay(r);
  }

  protected closeScanner(): void {
    clearTimeout(this.scanTimer);
    this.scanning.set(false);
    this.scanFound.set(null);
  }

  protected openTxn(t: Transaction): void {
    this.selected.set(t);
    this.detailOpen.set(true);
  }

  protected payAgain(t: Transaction, ev: Event): void {
    ev.stopPropagation();
    const c = this.store.upiContacts().find((x) => x.name === t.title);
    this.startPay(c ? { id: `upi-${c.id}`, name: c.name, upiId: c.upiId, hue: c.hue } : { id: `upi-${hueFrom(t.title)}`, name: t.title, upiId: slugVpa(t.title), hue: hueFrom(t.title) }, t.amount);
  }
}

// ── Helpers ──

function hueFrom(s: string): number {
  let h = 0;
  for (const ch of s) h = (h * 31 + ch.charCodeAt(0)) >>> 0;
  return h % 360;
}

function nameFromVpa(vpa: string): string {
  const handle = vpa.split('@')[0].replace(/\d+/g, ' ');
  const name = handle
    .split(/[._\-\s]+/)
    .filter(Boolean)
    .map((w) => w[0].toUpperCase() + w.slice(1))
    .join(' ');
  return name || vpa;
}

function slugVpa(title: string): string {
  return title.toLowerCase().replace(/[^a-z0-9]/g, '') + '@nexa';
}

/** Decorative, deterministic QR-like matrix (25×25) with three finder patterns. Not a scannable code. */
function buildQr(seed: string): { size: number; path: string } {
  const n = 25;
  let h = hueFrom(seed) + 7;
  const rand = () => {
    h = (h * 1103515245 + 12345) & 0x7fffffff;
    return h / 0x7fffffff;
  };
  const inFinder = (x: number, y: number) => (x < 8 && y < 8) || (x >= n - 8 && y < 8) || (x < 8 && y >= n - 8);
  const inLogo = (x: number, y: number) => x >= 10 && x <= 14 && y >= 10 && y <= 14;
  let path = '';
  for (let y = 0; y < n; y++) {
    for (let x = 0; x < n; x++) {
      if (inFinder(x, y) || inLogo(x, y)) continue;
      if (rand() > 0.52) path += `M${x} ${y}h1v1h-1z`;
    }
  }
  for (const [fx, fy] of [[0, 0], [n - 7, 0], [0, n - 7]]) {
    path += `M${fx} ${fy}h7v7h-7zM${fx + 1} ${fy + 1}v5h5v-5z`; // ring (evenodd)
    path += `M${fx + 2} ${fy + 2}h3v3h-3z`;
  }
  return { size: n, path };
}

function qrSvg(qr: { size: number; path: string }, name: string, upiId: string): string {
  const esc = (s: string) => s.replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]!);
  return `<svg xmlns="http://www.w3.org/2000/svg" width="480" height="600" viewBox="0 0 480 600">
<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#7c5cff"/><stop offset="1" stop-color="#3b82f6"/></linearGradient></defs>
<rect width="480" height="600" rx="36" fill="url(#g)"/>
<text x="240" y="64" text-anchor="middle" font-family="system-ui,Segoe UI,sans-serif" font-size="26" font-weight="800" fill="#fff">NexaBank UPI</text>
<rect x="60" y="100" width="360" height="360" rx="28" fill="#fff"/>
<g transform="translate(90 130) scale(12)"><path d="${qr.path}" fill="#0d0f24" fill-rule="evenodd"/></g>
<rect x="216" y="256" width="48" height="48" rx="12" fill="url(#g)"/><text x="240" y="289" text-anchor="middle" font-family="system-ui,sans-serif" font-size="24" font-weight="800" fill="#fff">N</text>
<text x="240" y="510" text-anchor="middle" font-family="system-ui,Segoe UI,sans-serif" font-size="24" font-weight="700" fill="#fff">${esc(name)}</text>
<text x="240" y="546" text-anchor="middle" font-family="ui-monospace,Consolas,monospace" font-size="18" fill="#e9e6ff">${esc(upiId)}</text>
<text x="240" y="580" text-anchor="middle" font-family="system-ui,sans-serif" font-size="12" fill="#cfc8ff">Demo QR · NexaBank is fictional</text>
</svg>`;
}
