import { Injectable, computed, effect, inject, signal, untracked } from '@angular/core';
import { API_CONFIG } from '../api/api.config';
import { BankingApi, BankingError, MoneyMovement } from '../api/banking.api';
import {
  Account,
  AppNotification,
  BankCard,
  BankSnapshot,
  Biller,
  CardSecrets,
  CategoryId,
  Payee,
  SavingsGoal,
  Transaction,
  TransferRequest,
  UpiContact,
  UserProfile,
} from '../models/banking.models';
import { AuthService } from './auth.service';
import { categoryTotals, monthlySummary, pctChange, startOfMonth } from './insights';
import { StorageService } from './storage.service';

/** Alert kinds only the bank's server may create (http mode). */
const SERVER_KINDS = new Set<AppNotification['kind']>(['credit', 'debit', 'security']);

/**
 * True when a failed call may still have been applied: no answer came (network), or the server
 * failed part-way (5xx). A 4xx answer or a cancelled PIN sheet means nothing changed.
 */
function outcomeUnknown(e: unknown): boolean {
  if (!(e instanceof BankingError)) return true;
  if (e.code === 'STEP_UP_CANCELLED') return false;
  return e.status === 0 || (e.status !== undefined && e.status >= 500);
}

/**
 * Signal-based state for all banking data. Components read signals and call
 * methods here; the store talks to whichever {@link BankingApi} is provided.
 */
@Injectable({ providedIn: 'root' })
export class BankStore {
  private readonly api = inject(BankingApi);
  private readonly auth = inject(AuthService);
  private readonly remote = inject(API_CONFIG).mode === 'http';

  readonly ready = signal(false);
  readonly profile = signal<UserProfile | null>(null);
  readonly accounts = signal<Account[]>([]);
  readonly transactions = signal<Transaction[]>([]);
  readonly payees = signal<Payee[]>([]);
  readonly cards = signal<BankCard[]>([]);
  readonly billers = signal<Biller[]>([]);
  readonly goals = signal<SavingsGoal[]>([]);
  readonly upiContacts = signal<UpiContact[]>([]);
  readonly notifications = signal<AppNotification[]>([]);
  readonly budgets = signal<Partial<Record<CategoryId, number>>>({});

  /** Privacy mode blurs every amount in the UI (persisted). */
  private readonly storage = inject(StorageService);
  readonly privacy = this.storage.persisted<boolean>('privacy', false);

  // ── Derived state ──
  readonly fullName = computed(() => {
    const p = this.profile();
    return p ? `${p.firstName} ${p.lastName}` : '';
  });
  readonly initials = computed(() => {
    const p = this.profile();
    return p ? (p.firstName[0] + (p.lastName[0] ?? '')).toUpperCase() : '';
  });
  readonly liquidAccounts = computed(() => this.accounts().filter((a) => a.type !== 'fixed-deposit'));
  readonly deposits = computed(() => this.accounts().filter((a) => a.type === 'fixed-deposit'));
  readonly primaryAccount = computed(() => this.accounts().find((a) => a.primary) ?? this.accounts()[0]);
  readonly totalBalance = computed(() => this.liquidAccounts().reduce((s, a) => s + a.balance, 0));
  readonly totalDeposits = computed(() => this.deposits().reduce((s, a) => s + a.balance, 0));
  readonly totalGoals = computed(() => this.goals().reduce((s, g) => s + g.saved, 0));
  readonly netWorth = computed(() => this.totalBalance() + this.totalDeposits() + this.totalGoals());
  readonly unreadCount = computed(() => this.notifications().filter((n) => !n.read).length);
  readonly creditCard = computed(() => this.cards().find((c) => c.kind === 'credit'));
  readonly dueBills = computed(() =>
    this.billers()
      .filter((b) => b.status !== 'paid')
      .sort((a, b) => a.dueDate.localeCompare(b.dueDate)),
  );

  readonly months = computed(() => monthlySummary(this.transactions(), 6));
  readonly thisMonth = computed(() => this.months()[this.months().length - 1]);
  readonly lastMonth = computed(() => this.months()[this.months().length - 2]);
  readonly expenseChange = computed(() => pctChange(this.thisMonth()?.expense ?? 0, this.lastMonth()?.expense ?? 0));
  readonly incomeChange = computed(() => pctChange(this.thisMonth()?.income ?? 0, this.lastMonth()?.income ?? 0));
  readonly categoriesThisMonth = computed(() => categoryTotals(this.transactions(), startOfMonth(0)));

  constructor() {
    // Signing out drops the cached load, so the next sign-in fetches that user's data.
    // In http mode the previous customer's data is also cleared from memory straight away.
    effect(() => {
      if (this.auth.session()) return;
      untracked(() => {
        this.reset();
        if (this.remote) this.clear();
      });
    });
  }

  /** Load everything once after login. Safe to call repeatedly. */
  private loading?: Promise<void>;
  load(): Promise<void> {
    this.loading ??= this.api.getSnapshot().then((s) => this.apply(s));
    return this.loading;
  }

  /** Clears the cached load so the next `load()` refetches (e.g. after reset). */
  reset(): void {
    this.loading = undefined;
    this.ready.set(false);
  }

  private clear(): void {
    this.profile.set(null);
    for (const list of [this.accounts, this.transactions, this.payees, this.cards, this.billers, this.goals, this.upiContacts, this.notifications]) {
      (list as { set(v: unknown[]): void }).set([]);
    }
    this.budgets.set({});
  }

  private apply(s: BankSnapshot): void {
    const session = this.auth.session();
    let profile = s.profile;
    // Mock mode: a freshly registered user sees the demo data under their own name.
    if (!this.remote && session && session.email !== s.profile.email) {
      const [first, ...rest] = session.name.split(' ');
      profile = {
        ...profile,
        firstName: first,
        lastName: rest.join(' '),
        email: session.email,
        upiId: first.toLowerCase().replace(/[^a-z]/g, '') + '@nexa',
      };
    }
    this.profile.set(profile);
    this.accounts.set(s.accounts);
    this.transactions.set(s.transactions);
    this.payees.set(s.payees);
    this.cards.set(s.cards);
    this.billers.set(s.billers);
    this.goals.set(s.goals);
    this.upiContacts.set(s.upiContacts);
    this.notifications.set(s.notifications);
    this.budgets.set(s.budgets);
    this.ready.set(true);
  }

  accountById(id: string): Account | undefined {
    return this.accounts().find((a) => a.id === id);
  }

  // ── Mutations ──
  private patchAccount(a: Account) {
    this.accounts.update((list) => list.map((x) => (x.id === a.id ? a : x)));
  }
  private prependTxn(t: Transaction) {
    this.transactions.update((list) => [t, ...list]);
  }
  private applyMovement({ transaction, account }: MoneyMovement) {
    this.patchAccount(account);
    this.prependTxn(transaction);
  }
  private putCard(card: BankCard) {
    this.cards.update((l) => l.map((c) => (c.id === card.id ? card : c)));
  }
  private putBiller(b: Biller) {
    this.billers.update((l) => (l.some((x) => x.id === b.id) ? l.map((x) => (x.id === b.id ? b : x)) : [b, ...l]));
  }

  async transfer(req: TransferRequest): Promise<Transaction> {
    const { transaction, account } = await this.api.transfer(req);
    this.patchAccount(account);
    this.prependTxn(transaction);
    this.payees.update((l) => l.map((p) => (p.id === req.payee.id ? { ...p, lastPaid: transaction.date } : p)));
    void this.notify({ kind: 'debit', title: `₹${req.amount.toLocaleString('en-IN')} sent to ${req.payee.name}`, body: `${req.mode} · Ref ${transaction.reference}`, link: '/app/accounts' });
    return transaction;
  }

  async payBill(billerId: string, amount: number, fromAccountId: string): Promise<Transaction> {
    const { transaction, account, biller, card } = await this.api.payBill({ billerId, amount, fromAccountId });
    this.patchAccount(account);
    this.prependTxn(transaction);
    this.putBiller(biller);
    // Http mode: a bill for your own NexaBank credit card also lowers that card's outstanding.
    if (card) this.putCard(card);
    void this.notify({ kind: 'debit', title: `${biller.provider} bill paid`, body: `₹${amount.toLocaleString('en-IN')} · Ref ${transaction.reference}`, link: '/app/bills' });
    return transaction;
  }

  async addMoney(accountId: string, amount: number, source: string): Promise<Transaction> {
    const { transaction, account } = await this.api.addMoney(accountId, amount, source);
    this.patchAccount(account);
    this.prependTxn(transaction);
    void this.notify({ kind: 'credit', title: `₹${amount.toLocaleString('en-IN')} added`, body: `Credited to ${account.name} from ${source}.`, link: '/app/accounts' });
    return transaction;
  }

  async savePayee(p: Payee): Promise<Payee> {
    const saved = await this.api.savePayee(p);
    this.payees.update((l) => (l.some((x) => x.id === saved.id) ? l.map((x) => (x.id === saved.id ? saved : x)) : [saved, ...l]));
    return saved;
  }

  async saveBiller(b: Biller): Promise<Biller> {
    const saved = await this.api.saveBiller(b);
    this.putBiller(saved);
    return saved;
  }

  /**
   * Optimistic card update (controls, freeze, limits). Rolls back on failure, including a PIN
   * sheet that was cancelled (http mode asks for the MPIN when the change loosens the card).
   * Only this card goes back, so a change to another card while the sheet was open stays.
   * Http mode: when no answer came (network, 5xx), the server may have applied it anyway, so the
   * card is then read back from the server instead of trusting the rollback.
   */
  async updateCard(card: BankCard): Promise<void> {
    const before = this.cards().find((c) => c.id === card.id);
    this.cards.update((l) => l.map((c) => (c.id === card.id ? card : c)));
    try {
      await this.api.updateCard(card, before);
    } catch (e) {
      if (before) this.cards.update((l) => l.map((c) => (c.id === card.id && c === card ? before : c)));
      if (this.remote && outcomeUnknown(e)) void this.resyncCard(card.id, before);
      throw e;
    }
  }

  /** Reads one card back from the server, unless the user has changed it again in the meantime. */
  private async resyncCard(id: string, shown: BankCard | undefined): Promise<void> {
    try {
      const fresh = (await this.api.getSnapshot()).cards.find((c) => c.id === id);
      if (fresh) this.cards.update((l) => l.map((c) => (c.id === id && c === shown ? fresh : c)));
    } catch {
      // Still unreachable: the next load shows the server's state.
    }
  }

  /** Full number, CVV and expiry. Kept by the caller only while shown; never stored here. */
  revealCard(cardId: string): Promise<CardSecrets> {
    return this.api.revealCard(cardId);
  }

  async blockCard(cardId: string, reason: string): Promise<BankCard> {
    const card = await this.api.blockCard(cardId, reason);
    this.putCard(card);
    return card;
  }

  async replaceCard(cardId: string): Promise<BankCard> {
    const card = await this.api.replaceCard(cardId);
    this.putCard(card);
    return card;
  }

  /** Pays the credit card bill from a bank account. */
  async payCard(cardId: string, amount: number, fromAccountId: string): Promise<Transaction> {
    const res = await this.api.payCard(cardId, amount, fromAccountId);
    this.applyMovement(res);
    this.putCard(res.card);
    if (res.biller) this.putBiller(res.biller);
    void this.notify({ kind: 'debit', title: `${res.card.name} bill paid`, body: `₹${amount.toLocaleString('en-IN')} · Ref ${res.transaction.reference}`, link: '/app/cards' });
    return res.transaction;
  }

  /** Turns all reward points into a statement credit. */
  async redeemCard(cardId: string): Promise<{ value: number; points: number }> {
    const { card, value, points, biller } = await this.api.redeemCard(cardId);
    this.putCard(card);
    if (biller) this.putBiller(biller);
    return { value, points };
  }

  async saveGoal(g: SavingsGoal): Promise<SavingsGoal> {
    const saved = await this.api.saveGoal(g);
    this.goals.update((l) => (l.some((x) => x.id === saved.id) ? l.map((x) => (x.id === saved.id ? saved : x)) : [...l, saved]));
    return saved;
  }

  /** With `refundTo`, the goal's savings go back to that account. Returns the refund, if any. */
  async deleteGoal(id: string, refundTo?: string): Promise<Transaction | null> {
    const name = this.goals().find((g) => g.id === id)?.name ?? '';
    const refund = await this.api.deleteGoal(id, refundTo);
    this.goals.update((l) => l.filter((g) => g.id !== id));
    if (!refund) return null;
    this.applyMovement(refund);
    const amount = refund.transaction.amount;
    void this.notify({ kind: 'credit', title: `₹${amount.toLocaleString('en-IN')} added`, body: `Credited to ${refund.account.name} from goal “${name}”.`, link: '/app/accounts' });
    return refund.transaction;
  }

  async fundGoal(goalId: string, amount: number, fromAccountId: string): Promise<void> {
    const { goal, account, transaction } = await this.api.fundGoal(goalId, amount, fromAccountId);
    this.patchAccount(account);
    this.prependTxn(transaction);
    this.goals.update((l) => l.map((g) => (g.id === goal.id ? goal : g)));
  }

  async openFixedDeposit(amount: number, months: number, rate: number, fromAccountId: string): Promise<Account> {
    const { deposit, account, transaction } = await this.api.openFixedDeposit(amount, months, rate, fromAccountId);
    this.patchAccount(account);
    this.prependTxn(transaction);
    this.accounts.update((l) => [...l, deposit]);
    void this.notify({ kind: 'info', title: 'Fixed Deposit opened', body: `₹${amount.toLocaleString('en-IN')} for ${months} months at ${deposit.interestRate ?? rate}% p.a.`, link: '/app/accounts' });
    return deposit;
  }

  async updateProfile(p: UserProfile): Promise<void> {
    this.profile.set(await this.api.updateProfile(p));
  }

  async setBudget(category: CategoryId, amount: number): Promise<void> {
    const next = { ...this.budgets(), [category]: amount };
    this.budgets.set(next);
    await this.api.setBudgets(next);
  }

  /**
   * Adds an in-app notification, unless the user turned that alert type (or the in-app channel)
   * off in Settings → Notifications. Security and info alerts are always delivered. In http mode
   * credit, debit and security alerts come from the server, so this only refreshes the list.
   */
  async notify(n: Omit<AppNotification, 'id' | 'time' | 'read'>): Promise<void> {
    if (this.remote && SERVER_KINDS.has(n.kind)) {
      // The server writes these itself, in the same transaction as the money move or the
      // PIN/password change, and refuses them from the client (400). Just pick them up.
      this.notifications.set(await this.api.getNotifications());
      return;
    }
    if (!this.wantsNotification(n.kind)) return;
    const full = await this.api.addNotification(n);
    this.notifications.update((l) => [full, ...l]);
  }

  private wantsNotification(kind: AppNotification['kind']): boolean {
    if (kind === 'security' || kind === 'info') return true;
    const prefs = this.storage.get<{ kinds?: Record<string, boolean>; channels?: { push?: boolean } } | null>('settings:notifications', null);
    if (!prefs) return true;
    if (prefs.channels?.push === false) return false;
    const key = { credit: 'credit', debit: 'debit', reminder: 'reminders', offer: 'offers' }[kind];
    return prefs.kinds?.[key] !== false;
  }

  async markRead(ids?: string[]): Promise<void> {
    const target = ids ?? this.notifications().filter((n) => !n.read).map((n) => n.id);
    this.notifications.update((l) => l.map((n) => (target.includes(n.id) ? { ...n, read: true } : n)));
    await this.api.markNotificationsRead(target);
  }
}
