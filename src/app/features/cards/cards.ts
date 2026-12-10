import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { CATEGORIES } from '../../core/data/categories';
import { BankCard, Biller, CardControls, Transaction } from '../../core/models/banking.models';
import { AuthService } from '../../core/services/auth.service';
import { BankStore } from '../../core/services/bank.store';
import { OnboardingService } from '../../core/services/onboarding.service';
import { StorageService } from '../../core/services/storage.service';
import { ToastService } from '../../core/services/toast.service';
import { ProgressRing } from '../../shared/charts/progress-ring';
import { TooltipDirective } from '../../shared/directives/tooltip.directive';
import { formatINR } from '../../shared/pipes/inr.pipe';
import { BankCardVisual, demoCardNumber } from '../../shared/ui/bank-card';
import { Icon } from '../../shared/ui/icon';
import { Modal } from '../../shared/ui/modal';
import { Money } from '../../shared/ui/money';
import { PinPad } from '../../shared/ui/pin-pad';
import { SuccessReceipt } from '../../shared/ui/success-receipt';
import { TxnDetail } from '../../shared/ui/txn-detail';
import { ReceiptRow, downloadReceipt } from '../../shared/utils/files';

type ControlKey = keyof CardControls;
type PinPurpose = 'reveal' | 'copy' | 'block';
type PayOption = 'total' | 'min' | 'other';

interface ControlInfo {
  key: ControlKey;
  label: string;
  hint: string;
  icon: string;
}

const CONTROLS: ControlInfo[] = [
  { key: 'online', label: 'Online payments', hint: 'Websites, apps and saved cards', icon: 'shopping-bag' },
  { key: 'international', label: 'International use', hint: 'Payments outside India and in foreign currency', icon: 'globe' },
  { key: 'contactless', label: 'Tap to pay', hint: 'Contactless payments up to ₹5,000 at shops', icon: 'nfc' },
  { key: 'atm', label: 'ATM withdrawals', hint: 'Cash from any ATM in India', icon: 'banknote' },
];

const BLOCK_REASONS = ['Lost', 'Stolen', 'Damaged', 'Suspicious activity'] as const;
type BlockReason = (typeof BLOCK_REASONS)[number];

/** Card details stay visible for this long after a PIN check. */
const REVEAL_SECONDS = 30;
/** Value of one reward point when redeemed as statement credit. */
const POINT_VALUE = 0.25;
const MIN_REDEEM = 500;

/** Same deterministic, Luhn-invalid demo number the shared card visual draws. */
const fullNumber = (c: BankCard): string => demoCardNumber(c);

@Component({
  selector: 'nx-cards',
  imports: [RouterLink, DatePipe, Icon, Money, Modal, PinPad, SuccessReceipt, TxnDetail, ProgressRing, BankCardVisual, TooltipDirective],
  templateUrl: './cards.html',
  styleUrl: './cards.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class CardsPage {
  protected readonly store = inject(BankStore);
  private readonly toast = inject(ToastService);
  private readonly onboarding = inject(OnboardingService);
  private readonly storage = inject(StorageService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly controls = CONTROLS;
  protected readonly blockReasons = BLOCK_REASONS;
  private readonly auth = inject(AuthService);
  /** The PIN shown in the demo hint: 1234, or a pointer to the one set in Settings. */
  protected get demoPin(): string {
    return this.auth.pinHint();
  }
  protected readonly pointValue = POINT_VALUE;
  protected readonly minRedeem = MIN_REDEEM;
  private readonly pad = viewChild(PinPad);

  // ── Selection / carousel ──
  protected readonly index = signal(0);
  protected readonly cards = this.store.cards;
  protected readonly card = computed<BankCard | undefined>(() => this.cards()[Math.min(this.index(), this.cards().length - 1)]);

  /** Blocked cards (lost / stolen). Kept per card id until a replacement is activated. */
  protected readonly blocked = this.storage.persisted<Record<string, { reason: BlockReason; on: string }>>('cards:blocked', {});
  protected readonly isBlocked = computed(() => {
    const c = this.card();
    return !!c && !!this.blocked()[c.id];
  });
  protected readonly blockInfo = computed(() => {
    const c = this.card();
    return c ? this.blocked()[c.id] : undefined;
  });

  protected readonly flipped = signal(false);
  protected readonly revealedId = signal<string | null>(null);
  protected readonly revealed = computed(() => !!this.card() && this.revealedId() === this.card()!.id);
  protected readonly revealLeft = signal(0);
  private revealTimer: ReturnType<typeof setInterval> | undefined;

  protected readonly number = computed(() => {
    const c = this.card();
    return c ? fullNumber(c).replace(/(\d{4})(?=\d)/g, '$1 ') : '';
  });

  protected readonly kindLabel = (c: BankCard) => ({ credit: 'Credit card', debit: 'Debit card', virtual: 'Virtual card' })[c.kind];

  // ── Credit usage ──
  protected readonly usage = computed(() => {
    const c = this.card();
    if (!c || !c.limit) return null;
    const used = Math.min(c.used, c.limit);
    return { used, limit: c.limit, available: Math.max(0, c.limit - used), ratio: used / c.limit };
  });
  protected readonly dueIn = computed(() => {
    const d = this.card()?.dueDate;
    if (!d) return null;
    const days = Math.ceil((new Date(d).setHours(0, 0, 0, 0) - new Date().setHours(0, 0, 0, 0)) / 86_400_000);
    return days;
  });
  protected readonly dueLabel = computed(() => {
    const n = this.dueIn();
    if (n === null) return '';
    if (n < 0) return `Overdue by ${-n} ${-n === 1 ? 'day' : 'days'}`;
    if (n === 0) return 'Due today';
    return `Due in ${n} ${n === 1 ? 'day' : 'days'}`;
  });
  protected readonly linkedAccount = computed(() => {
    const id = this.card()?.linkedAccountId;
    return id ? this.store.accountById(id) : undefined;
  });

  // ── Daily limit ──
  protected readonly limitDraft = signal<number | null>(null);
  protected readonly limitMax = computed(() => {
    const c = this.card();
    if (!c) return 100000;
    if (c.kind === 'credit') return Math.min(c.limit, 500000);
    if (c.kind === 'virtual') return Math.max(c.limit, 5000);
    return 200000;
  });
  protected readonly limitValue = computed(() => this.limitDraft() ?? this.card()?.dailyLimit ?? 0);
  protected readonly limitFill = computed(() => {
    const min = 5000;
    const max = this.limitMax();
    return ((this.limitValue() - min) / Math.max(1, max - min)) * 100;
  });
  protected readonly limitDirty = computed(() => this.limitDraft() !== null && this.limitDraft() !== this.card()?.dailyLimit);
  protected readonly saving = signal<string | null>(null);

  // ── Recent card activity ──
  protected readonly recent = computed(() => {
    const c = this.card();
    if (!c) return [];
    const list = this.store.transactions().filter((t) => t.mode === 'Card' || (t.category === 'bills' && t.title === c.name));
    return list.slice(0, 6);
  });
  protected readonly monthSpend = computed(() => {
    const now = new Date();
    return this.store
      .transactions()
      .filter((t) => t.mode === 'Card' && t.type === 'debit' && t.status === 'success')
      .filter((t) => {
        const d = new Date(t.date);
        return d.getMonth() === now.getMonth() && d.getFullYear() === now.getFullYear();
      })
      .reduce((s, t) => s + t.amount, 0);
  });
  protected readonly txnOpen = signal(false);
  protected readonly txn = signal<Transaction | null>(null);

  // ── PIN modal (reveal / block) ──
  protected readonly pinOpen = signal(false);
  protected readonly pinPurpose = signal<PinPurpose>('reveal');
  protected readonly pinError = signal('');
  protected readonly pinBusy = signal(false);
  private attempts = 0;

  // ── Freeze confirm (deep link) ──
  protected readonly freezeOpen = signal(false);

  // ── Block ──
  protected readonly blockOpen = signal(false);
  protected readonly blockReason = signal<BlockReason>('Lost');
  protected readonly replaceBusy = signal(false);

  // ── Pay bill ──
  protected readonly payOpen = signal(false);
  protected readonly payOption = signal<PayOption>('total');
  protected readonly payOther = signal<number | null>(null);
  protected readonly payFrom = signal('');
  protected readonly payBusy = signal(false);
  protected readonly payError = signal('');
  protected readonly payResult = signal<Transaction | null>(null);
  protected readonly creditCard = this.store.creditCard;
  protected readonly payAmount = computed(() => {
    const c = this.creditCard();
    if (!c) return 0;
    const o = this.payOption();
    if (o === 'total') return Math.round(c.used * 100) / 100;
    if (o === 'min') return Math.min(c.minDue ?? 0, c.used);
    return this.payOther() ?? 0;
  });
  protected readonly payAccount = computed(() => this.store.accountById(this.payFrom()) ?? this.store.primaryAccount());
  protected readonly payValidation = computed(() => {
    const c = this.creditCard();
    const amt = this.payAmount();
    const acc = this.payAccount();
    if (!c) return 'No credit card found.';
    if (!amt || amt <= 0) return 'Enter an amount greater than zero.';
    if (amt > c.used + 0.001) return `You only owe ${formatINR(c.used)}.`;
    if (acc && amt > acc.balance) return `Insufficient balance in ${acc.name}. Available: ${formatINR(acc.balance)}.`;
    return '';
  });
  protected readonly payRows = computed<ReceiptRow[]>(() => {
    const c = this.creditCard();
    const t = this.payResult();
    if (!c || !t) return [];
    return [
      { label: 'Card', value: `${c.name} ••${c.last4}` },
      { label: 'Paid from', value: `${this.payAccount()?.name ?? ''} ••${this.payAccount()?.number.slice(-4) ?? ''}` },
      { label: 'Outstanding now', value: formatINR(c.used) },
      { label: 'Reference', value: t.reference },
    ];
  });

  // ── Redeem ──
  protected readonly redeemOpen = signal(false);
  protected readonly redeemBusy = signal(false);
  protected readonly redeemValue = computed(() => Math.floor((this.creditCard()?.rewardPoints ?? 0) * POINT_VALUE));

  constructor() {
    this.destroyRef.onDestroy(() => clearInterval(this.revealTimer));

    // Reset per-card UI when the selection changes.
    effect(() => {
      this.card()?.id;
      untracked(() => {
        this.flipped.set(false);
        this.limitDraft.set(null);
      });
    });

    // Deep links: ?card=<id>  ?freeze=1  ?pay=1
    effect(() => {
      if (!this.store.ready()) return;
      const cards = this.cards();
      untracked(() => {
        const q = this.route.snapshot.queryParamMap;
        if (!q.keys.length) return;
        const id = q.get('card');
        if (id) {
          const i = cards.findIndex((c) => c.id === id);
          if (i >= 0) this.index.set(i);
          else this.toast.warning('Card not found', 'Showing your first card instead.');
        }
        if (q.get('freeze') === '1' && this.card() && !this.card()!.frozen) this.freezeOpen.set(true);
        if (q.get('pay') === '1') this.openPay();
        this.router.navigate([], { relativeTo: this.route, queryParams: {}, replaceUrl: true });
      });
    });
  }

  // ── Carousel ──
  protected select(i: number): void {
    const n = this.cards().length;
    if (!n) return;
    this.index.set((i + n) % n);
  }
  protected prev(): void {
    this.select(this.index() - 1);
  }
  protected next(): void {
    this.select(this.index() + 1);
  }

  private dragX: number | null = null;
  protected onDown(e: PointerEvent): void {
    this.dragX = e.clientX;
  }
  protected onUp(e: PointerEvent): void {
    if (this.dragX === null) return;
    const dx = e.clientX - this.dragX;
    this.dragX = null;
    if (Math.abs(dx) > 48) (dx < 0 ? this.next() : this.prev());
  }
  protected onKey(e: KeyboardEvent): void {
    if (e.key === 'ArrowLeft') {
      e.preventDefault();
      this.prev();
    } else if (e.key === 'ArrowRight') {
      e.preventDefault();
      this.next();
    }
  }

  // ── Reveal ──
  protected toggleReveal(): void {
    if (this.revealed()) {
      this.hideDetails();
      return;
    }
    this.openPin('reveal');
  }

  protected copyNumber(): void {
    if (this.revealed()) void this.copy(this.number(), 'Card number');
    else this.openPin('copy');
  }

  private openPin(purpose: PinPurpose): void {
    this.pinPurpose.set(purpose);
    this.pinError.set('');
    this.attempts = 0;
    this.pinOpen.set(true);
    setTimeout(() => (document.querySelector('.pin-modal nx-pin-pad') as HTMLElement | null)?.focus(), 80);
  }

  protected async onPin(pin: string): Promise<void> {
    if (!this.auth.checkPin(pin)) {
      this.attempts++;
      this.pad()?.reject();
      const left = 3 - this.attempts;
      if (left <= 0) {
        this.pinOpen.set(false);
        this.toast.error('Too many wrong attempts', 'For your security, try again in a moment.');
        return;
      }
      this.pinError.set(`Incorrect PIN. ${left} ${left === 1 ? 'attempt' : 'attempts'} left.`);
      return;
    }
    this.pinError.set('');
    if (this.pinPurpose() !== 'block') {
      this.pinOpen.set(false);
      this.showDetails();
      if (this.pinPurpose() === 'copy') void this.copy(this.number(), 'Card number');
    } else {
      this.pinBusy.set(true);
      await this.confirmBlock();
      this.pinBusy.set(false);
      this.pinOpen.set(false);
    }
  }

  private showDetails(): void {
    const c = this.card();
    if (!c) return;
    this.revealedId.set(c.id);
    this.revealLeft.set(REVEAL_SECONDS);
    clearInterval(this.revealTimer);
    this.revealTimer = setInterval(() => {
      const left = this.revealLeft() - 1;
      this.revealLeft.set(left);
      if (left <= 0) this.hideDetails();
    }, 1000);
  }

  protected hideDetails(): void {
    clearInterval(this.revealTimer);
    this.revealedId.set(null);
    this.flipped.set(false);
  }

  protected async copy(value: string, label: string): Promise<void> {
    try {
      await navigator.clipboard.writeText(value.replace(/\s/g, ''));
      this.toast.success(`${label} copied`);
    } catch {
      this.toast.error('Could not copy', 'Your browser blocked clipboard access.');
    }
  }

  // ── Freeze ──
  protected async toggleFreeze(c = this.card()): Promise<void> {
    if (!c || this.isBlocked()) return;
    const frozen = !c.frozen;
    this.saving.set('freeze');
    try {
      await this.store.updateCard({ ...c, frozen });
      if (frozen) {
        this.hideDetails();
        this.toast.success(`${c.name} frozen`, 'No new payments will go through until you unfreeze it.', {
          label: 'Undo',
          run: () => {
            const cur = this.cards().find((x) => x.id === c.id);
            if (cur) void this.store.updateCard({ ...cur, frozen: false });
          },
        });
        void this.store.notify({ kind: 'security', title: `Card ••${c.last4} frozen`, body: 'You froze this card from the Cards page.', link: '/app/cards' });
      } else {
        this.toast.success(`${c.name} is active again`, 'Payments will work as normal.');
      }
    } catch {
      this.toast.error('Could not update the card', 'Please try again.');
    } finally {
      this.saving.set(null);
      this.freezeOpen.set(false);
    }
  }

  // ── Controls ──
  protected async setControl(key: ControlKey, value: boolean): Promise<void> {
    const c = this.card();
    if (!c) return;
    this.saving.set(key);
    try {
      await this.store.updateCard({ ...c, controls: { ...c.controls, [key]: value } });
      const info = CONTROLS.find((x) => x.key === key)!;
      this.toast.success(`${info.label} ${value ? 'turned on' : 'turned off'}`, `For ${c.name} ••${c.last4}.`);
      this.onboarding.complete('card');
      if (key === 'international' && value) {
        void this.store.notify({ kind: 'security', title: 'International use turned on', body: `Card ••${c.last4} can now be used abroad.`, link: '/app/cards' });
      }
    } catch {
      this.toast.error('Could not update the control', 'Please try again.');
    } finally {
      this.saving.set(null);
    }
  }

  protected onLimit(e: Event): void {
    this.limitDraft.set(Number((e.target as HTMLInputElement).value));
  }

  protected async saveLimit(): Promise<void> {
    const c = this.card();
    const v = this.limitDraft();
    if (!c || v === null) return;
    this.saving.set('limit');
    try {
      await this.store.updateCard({ ...c, dailyLimit: v });
      this.limitDraft.set(null);
      this.onboarding.complete('card');
      this.toast.success('Daily limit updated', `${c.name} can now spend up to ${formatINR(v, { decimals: false })} a day.`);
    } catch {
      this.toast.error('Could not save the limit', 'Please try again.');
    } finally {
      this.saving.set(null);
    }
  }

  // ── Block & replace ──
  protected openBlock(): void {
    this.blockReason.set('Lost');
    this.blockOpen.set(true);
  }

  protected continueBlock(): void {
    this.blockOpen.set(false);
    this.openPin('block');
  }

  private async confirmBlock(): Promise<void> {
    const c = this.card();
    if (!c) return;
    try {
      await this.store.updateCard({ ...c, frozen: true, controls: { online: false, international: false, contactless: false, atm: false } });
      this.blocked.update((b) => ({ ...b, [c.id]: { reason: this.blockReason(), on: new Date().toISOString() } }));
      this.hideDetails();
      this.toast.success(`Card ••${c.last4} blocked`, c.kind === 'virtual' ? 'You can issue a new virtual card right away.' : 'A replacement is on its way. You can also activate it below.');
      void this.store.notify({
        kind: 'security',
        title: `Card ••${c.last4} blocked`,
        body: `Reported as ${this.blockReason().toLowerCase()}. ${c.kind === 'virtual' ? 'Issue a new virtual card any time.' : 'Replacement card dispatched to your address.'}`,
        link: '/app/cards',
      });
    } catch {
      this.toast.error('Could not block the card', 'Please try again or call 1800 000 0000.');
    }
  }

  protected async activateReplacement(): Promise<void> {
    const c = this.card();
    if (!c) return;
    this.replaceBusy.set(true);
    try {
      let last4 = c.last4;
      while (last4 === c.last4) last4 = String(1000 + Math.floor(Math.random() * 9000));
      const cvv = String(100 + Math.floor(Math.random() * 900));
      const now = new Date();
      const expiry = `${String(now.getMonth() + 1).padStart(2, '0')}/${String((now.getFullYear() + 5) % 100).padStart(2, '0')}`;
      await this.store.updateCard({
        ...c,
        last4,
        cvv,
        expiry,
        frozen: false,
        controls: { online: true, international: false, contactless: c.kind !== 'virtual', atm: c.kind === 'debit' },
      });
      this.blocked.update((b) => {
        const { [c.id]: _, ...rest } = b;
        return rest;
      });
      this.toast.success(`New card ••${last4} is active`, 'Your old card number no longer works.');
      void this.store.notify({ kind: 'security', title: `New card ••${last4} activated`, body: `It replaces card ••${c.last4}.`, link: '/app/cards' });
    } catch {
      this.toast.error('Could not activate the card', 'Please try again.');
    } finally {
      this.replaceBusy.set(false);
    }
  }

  // ── Pay bill ──
  protected openPay(): void {
    const c = this.creditCard();
    if (!c) {
      this.toast.info('No credit card', 'You do not have a NexaBank credit card yet.');
      return;
    }
    this.payOption.set(c.used > 0 ? 'total' : 'other');
    this.payOther.set(null);
    this.payFrom.set(this.store.primaryAccount()?.id ?? '');
    this.payError.set('');
    this.payResult.set(null);
    this.payOpen.set(true);
  }

  protected onPayOther(e: Event): void {
    const v = (e.target as HTMLInputElement).value.replace(/[^\d.]/g, '');
    this.payOther.set(v ? Number(v) : null);
    this.payOption.set('other');
    this.payError.set('');
  }

  protected async submitPay(): Promise<void> {
    const c = this.creditCard();
    const acc = this.payAccount();
    if (!c || !acc || this.payValidation()) return;
    const amount = this.payAmount();
    this.payBusy.set(true);
    this.payError.set('');
    try {
      // Card bills settle through the normal bill rails so balance, history and notifications all update.
      let biller = this.store.billers().find((b) => b.category === 'credit-card' && b.consumerNumber === c.last4);
      if (!biller) {
        const fresh: Biller = {
          id: 'b-cc-' + c.id,
          category: 'credit-card',
          provider: c.name,
          consumerNumber: c.last4,
          nickname: `${c.name} ••${c.last4}`,
          amountDue: c.used,
          dueDate: c.dueDate ?? new Date().toISOString(),
          status: 'due',
          autopay: false,
        };
        biller = await this.store.saveBiller(fresh);
      } else {
        biller = await this.store.saveBiller({ ...biller, amountDue: c.used, status: 'due', dueDate: c.dueDate ?? biller.dueDate });
      }
      const t = await this.store.payBill(biller.id, amount, acc.id);
      const cur = this.cards().find((x) => x.id === c.id) ?? c;
      const used = Math.max(0, Math.round((cur.used - amount) * 100) / 100);
      await this.store.updateCard({ ...cur, used, minDue: Math.max(0, Math.round(((cur.minDue ?? 0) - amount) * 100) / 100) });
      if (used > 0) await this.store.saveBiller({ ...biller, amountDue: used, status: 'due' });
      this.payResult.set(t);
    } catch (e) {
      this.payError.set(e instanceof Error ? e.message : 'Payment failed. Please try again.');
    } finally {
      this.payBusy.set(false);
    }
  }

  protected payReceipt(): void {
    const t = this.payResult();
    const c = this.creditCard();
    if (!t || !c) return;
    downloadReceipt({ title: `${c.name} bill payment`, amount: t.amount, direction: 'debit', status: t.status, reference: t.reference, date: t.date, rows: this.payRows() });
    this.toast.success('Receipt downloaded', 'Open it and press Ctrl + P to save as PDF.');
  }

  // ── Redeem ──
  protected async redeem(): Promise<void> {
    const c = this.creditCard();
    if (!c || (c.rewardPoints ?? 0) < MIN_REDEEM) return;
    const value = this.redeemValue();
    const points = c.rewardPoints ?? 0;
    this.redeemBusy.set(true);
    try {
      await this.store.updateCard({ ...c, rewardPoints: 0, used: Math.max(0, Math.round((c.used - value) * 100) / 100) });
      this.redeemOpen.set(false);
      this.toast.success(`${formatINR(value, { decimals: false })} credited`, `${points.toLocaleString('en-IN')} points redeemed against your card bill.`);
      void this.store.notify({ kind: 'credit', title: 'Reward points redeemed', body: `${formatINR(value, { decimals: false })} statement credit on card ••${c.last4}.`, link: '/app/cards' });
    } catch {
      this.toast.error('Could not redeem points', 'Please try again.');
    } finally {
      this.redeemBusy.set(false);
    }
  }

  // ── Activity ──
  protected openTxn(t: Transaction): void {
    this.txn.set(t);
    this.txnOpen.set(true);
  }

  protected icon(t: Transaction): string {
    return CATEGORIES[t.category]?.icon ?? 'credit-card';
  }

  protected readonly fmt = formatINR;
}
