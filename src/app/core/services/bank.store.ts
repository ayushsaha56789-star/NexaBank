import { Injectable, computed, inject, signal } from '@angular/core';
import { BankingApi } from '../api/banking.api';
import {
  Account,
  AppNotification,
  BankCard,
  BankSnapshot,
  Biller,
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

/**
 * Signal-based state for all banking data. Components read signals and call
 * methods here; the store talks to whichever {@link BankingApi} is provided.
 */
@Injectable({ providedIn: 'root' })
export class BankStore {
  private readonly api = inject(BankingApi);
  private readonly auth = inject(AuthService);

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

  private apply(s: BankSnapshot): void {
    const session = this.auth.session();
    let profile = s.profile;
    // A freshly registered user sees the demo data under their own name.
    if (session && session.email !== s.profile.email) {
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

  async transfer(req: TransferRequest): Promise<Transaction> {
    const { transaction, account } = await this.api.transfer(req);
    this.patchAccount(account);
    this.prependTxn(transaction);
    this.payees.update((l) => l.map((p) => (p.id === req.payee.id ? { ...p, lastPaid: transaction.date } : p)));
    void this.notify({ kind: 'debit', title: `₹${req.amount.toLocaleString('en-IN')} sent to ${req.payee.name}`, body: `${req.mode} · Ref ${transaction.reference}`, link: '/app/accounts' });
    return transaction;
  }

  async payBill(billerId: string, amount: number, fromAccountId: string): Promise<Transaction> {
    const { transaction, account, biller } = await this.api.payBill({ billerId, amount, fromAccountId });
    this.patchAccount(account);
    this.prependTxn(transaction);
    this.billers.update((l) => l.map((b) => (b.id === biller.id ? biller : b)));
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
    this.billers.update((l) => (l.some((x) => x.id === saved.id) ? l.map((x) => (x.id === saved.id ? saved : x)) : [saved, ...l]));
    return saved;
  }

  /** Optimistic card update (controls, freeze, limits). Rolls back on failure. */
  async updateCard(card: BankCard): Promise<void> {
    const prev = this.cards();
    this.cards.update((l) => l.map((c) => (c.id === card.id ? card : c)));
    try {
      await this.api.updateCard(card);
    } catch (e) {
      this.cards.set(prev);
      throw e;
    }
  }

  async saveGoal(g: SavingsGoal): Promise<SavingsGoal> {
    const saved = await this.api.saveGoal(g);
    this.goals.update((l) => (l.some((x) => x.id === saved.id) ? l.map((x) => (x.id === saved.id ? saved : x)) : [...l, saved]));
    return saved;
  }

  async deleteGoal(id: string): Promise<void> {
    await this.api.deleteGoal(id);
    this.goals.update((l) => l.filter((g) => g.id !== id));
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
    void this.notify({ kind: 'info', title: 'Fixed Deposit opened', body: `₹${amount.toLocaleString('en-IN')} for ${months} months at ${rate}% p.a.`, link: '/app/accounts' });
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
   * off in Settings → Notifications. Security and info alerts are always delivered.
   */
  async notify(n: Omit<AppNotification, 'id' | 'time' | 'read'>): Promise<void> {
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
