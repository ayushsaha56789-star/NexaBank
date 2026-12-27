import { Injectable, inject } from '@angular/core';
import { createSeedSnapshot } from '../data/mock-data';
import {
  Account,
  AppNotification,
  BankCard,
  BankSnapshot,
  BillPaymentRequest,
  Biller,
  CardSecrets,
  CategoryId,
  MIN_REDEEM_POINTS,
  Payee,
  REWARD_POINT_VALUE,
  SavingsGoal,
  Transaction,
  TransferRequest,
  UserProfile,
} from '../models/banking.models';
import { delay } from '../services/auth.service';
import { StorageService } from '../services/storage.service';
import { demoCardNumber } from '../../shared/ui/bank-card';
import { BankingApi, BankingError, MoneyMovement } from './banking.api';

export { BankingError };

const KEY = 'bank';
const SEED_VERSION = 3;

/** LocalStorage-backed implementation of the banking API with realistic latency. */
@Injectable()
export class MockBankingApi extends BankingApi {
  private readonly storage = inject(StorageService);
  private db: BankSnapshot = this.load();

  private load(): BankSnapshot {
    const saved = this.storage.get<{ v: number; data: BankSnapshot } | null>(KEY, null);
    const db = saved?.v === SEED_VERSION ? saved.data : createSeedSnapshot();
    this.migrateBlockedCards(db);
    this.storage.set(KEY, { v: SEED_VERSION, data: db });
    return db;
  }

  /** Blocked cards used to live in their own 'cards:blocked' key; they're now part of the card. */
  private migrateBlockedCards(db: BankSnapshot): void {
    const legacy = this.storage.get<Record<string, { reason: string; on: string }> | null>('cards:blocked', null);
    if (!legacy) return;
    db.cards = db.cards.map((c) => (legacy[c.id] ? { ...c, status: 'blocked', blockedReason: legacy[c.id].reason, blockedOn: legacy[c.id].on } : c));
    this.storage.remove('cards:blocked');
  }

  private card(id: string): BankCard {
    const c = this.db.cards.find((x) => x.id === id);
    if (!c) throw new BankingError('Card not found');
    return c;
  }

  private putCard(card: BankCard): BankCard {
    this.db.cards = this.db.cards.map((c) => (c.id === card.id ? card : c));
    return { ...card };
  }

  private persist(): void {
    this.storage.set(KEY, { v: SEED_VERSION, data: this.db });
  }

  private account(id: string): Account {
    const a = this.db.accounts.find((x) => x.id === id);
    if (!a) throw new BankingError('Account not found');
    return a;
  }

  private debit(accountId: string, amount: number, t: Partial<Transaction>): MoneyMovement {
    const acc = this.account(accountId);
    if (amount <= 0) throw new BankingError('Enter an amount greater than zero.');
    if (acc.balance < amount) throw new BankingError('Insufficient balance in ' + acc.name + '.');
    acc.balance = round2(acc.balance - amount);
    const txn = this.record({ ...t, amount, type: 'debit', accountId, balanceAfter: acc.balance });
    return { transaction: txn, account: { ...acc } };
  }

  private record(t: Partial<Transaction>): Transaction {
    const txn: Transaction = {
      id: 'txn_' + Date.now().toString(36),
      date: new Date().toISOString(),
      title: 'Transaction',
      subtitle: '',
      category: 'transfers',
      amount: 0,
      type: 'debit',
      mode: 'IMPS',
      status: 'success',
      accountId: 'acc-sav',
      reference: randomDigits(12),
      ...t,
    };
    this.db.transactions = [txn, ...this.db.transactions];
    return txn;
  }

  async getSnapshot(): Promise<BankSnapshot> {
    await delay(450);
    return structuredClone(this.db);
  }

  async transfer(req: TransferRequest): Promise<MoneyMovement> {
    await delay(1400);
    const movement = this.debit(req.fromAccountId, req.amount, {
      title: req.payee.name,
      subtitle: req.note?.trim() || `${req.mode} transfer · ${req.payee.bank}`,
      category: 'transfers',
      mode: req.mode === 'UPI' ? 'UPI' : req.mode,
      reference: req.mode === 'NEFT' ? 'NEXAN' + randomDigits(11) : req.mode === 'RTGS' ? 'NEXAR' + randomDigits(16) : randomDigits(12),
      note: req.note,
    });
    const p = this.db.payees.find((x) => x.id === req.payee.id);
    if (p) p.lastPaid = movement.transaction.date;
    this.persist();
    return movement;
  }

  async payBill(req: BillPaymentRequest): Promise<MoneyMovement & { biller: Biller }> {
    await delay(1300);
    const biller = this.db.billers.find((b) => b.id === req.billerId);
    if (!biller) throw new BankingError('Biller not found');
    const movement = this.debit(req.fromAccountId, req.amount, {
      title: biller.provider,
      subtitle: `${biller.nickname} · Bill payment`,
      category: 'bills',
      mode: 'UPI',
    });
    biller.amountDue = 0;
    biller.status = 'paid';
    this.persist();
    return { ...movement, biller: { ...biller } };
  }

  async addMoney(accountId: string, amount: number, source: string): Promise<MoneyMovement> {
    await delay(1200);
    const acc = this.account(accountId);
    acc.balance = round2(acc.balance + amount);
    const txn = this.record({
      title: 'Money added',
      subtitle: `From ${source}`,
      category: 'income',
      amount,
      type: 'credit',
      mode: 'UPI',
      accountId,
      balanceAfter: acc.balance,
    });
    this.persist();
    return { transaction: txn, account: { ...acc } };
  }

  async savePayee(payee: Payee): Promise<Payee> {
    await delay(800);
    const i = this.db.payees.findIndex((p) => p.id === payee.id);
    if (i >= 0) this.db.payees[i] = payee;
    else this.db.payees = [payee, ...this.db.payees];
    this.persist();
    return payee;
  }

  async saveBiller(biller: Biller): Promise<Biller> {
    await delay(500);
    const i = this.db.billers.findIndex((b) => b.id === biller.id);
    if (i >= 0) this.db.billers[i] = biller;
    else this.db.billers = [biller, ...this.db.billers];
    this.persist();
    return biller;
  }

  async updateCard(card: BankCard): Promise<BankCard> {
    await delay(350);
    const saved = this.putCard(card);
    this.persist();
    return saved;
  }

  async revealCard(cardId: string): Promise<CardSecrets> {
    await delay(300);
    const c = this.card(cardId);
    return { number: demoCardNumber(c), cvv: c.cvv, expiry: c.expiry };
  }

  async blockCard(cardId: string, reason: string): Promise<BankCard> {
    await delay(600);
    const c = this.card(cardId);
    const card = this.putCard({
      ...c,
      frozen: true,
      controls: { online: false, international: false, contactless: false, atm: false },
      status: 'blocked',
      blockedReason: reason,
      blockedOn: new Date().toISOString(),
    });
    this.persist();
    return card;
  }

  async replaceCard(cardId: string): Promise<BankCard> {
    await delay(900);
    const { blockedReason: _r, blockedOn: _o, ...c } = this.card(cardId);
    let last4 = c.last4;
    while (last4 === c.last4) last4 = String(1000 + Math.floor(Math.random() * 9000));
    const now = new Date();
    const card = this.putCard({
      ...c,
      last4,
      cvv: String(100 + Math.floor(Math.random() * 900)),
      expiry: `${String(now.getMonth() + 1).padStart(2, '0')}/${String((now.getFullYear() + 5) % 100).padStart(2, '0')}`,
      frozen: false,
      controls: { online: true, international: false, contactless: c.kind !== 'virtual', atm: c.kind === 'debit' },
      status: 'active',
    });
    this.persist();
    return card;
  }

  /** Card bills settle through the bill rails, so the card also shows up under Bills. */
  async payCard(cardId: string, amount: number, fromAccountId: string): Promise<MoneyMovement & { card: BankCard; biller: Biller }> {
    await delay(1300);
    const c = this.card(cardId);
    if (amount > c.used + 0.001) throw new BankingError(`You only owe ₹${c.used.toLocaleString('en-IN')}.`);
    let biller = this.db.billers.find((b) => b.category === 'credit-card' && b.consumerNumber === c.last4);
    if (!biller) {
      biller = {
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
      this.db.billers = [biller, ...this.db.billers];
    }
    const movement = this.debit(fromAccountId, amount, {
      title: biller.provider,
      subtitle: `${biller.nickname} · Bill payment`,
      category: 'bills',
      mode: 'UPI',
    });
    const used = Math.max(0, round2(c.used - amount));
    const card = this.putCard({ ...c, used, minDue: Math.max(0, round2((c.minDue ?? 0) - amount)) });
    biller.amountDue = used;
    biller.status = used > 0 ? 'due' : 'paid';
    if (c.dueDate) biller.dueDate = c.dueDate;
    this.persist();
    return { ...movement, card, biller: { ...biller } };
  }

  async redeemCard(cardId: string): Promise<{ card: BankCard; value: number; points: number }> {
    await delay(700);
    const c = this.card(cardId);
    const points = c.rewardPoints ?? 0;
    if (points < MIN_REDEEM_POINTS) throw new BankingError(`You need at least ${MIN_REDEEM_POINTS} points to redeem.`);
    const value = Math.floor(points * REWARD_POINT_VALUE);
    const card = this.putCard({ ...c, rewardPoints: 0, used: Math.max(0, round2(c.used - value)) });
    this.persist();
    return { card, value, points };
  }

  async saveGoal(goal: SavingsGoal): Promise<SavingsGoal> {
    await delay(700);
    const i = this.db.goals.findIndex((g) => g.id === goal.id);
    if (i >= 0) this.db.goals[i] = goal;
    else this.db.goals = [...this.db.goals, goal];
    this.persist();
    return goal;
  }

  async deleteGoal(id: string, refundTo?: string): Promise<MoneyMovement | null> {
    await delay(500);
    const goal = this.db.goals.find((g) => g.id === id);
    if (!goal) throw new BankingError('Goal not found');
    let refund: MoneyMovement | null = null;
    if (refundTo && goal.saved > 0) {
      await delay(700);
      const acc = this.account(refundTo);
      acc.balance = round2(acc.balance + goal.saved);
      const transaction = this.record({
        title: 'Money added',
        subtitle: `From goal “${goal.name}”`,
        category: 'income',
        amount: goal.saved,
        type: 'credit',
        mode: 'UPI',
        accountId: acc.id,
        balanceAfter: acc.balance,
      });
      refund = { transaction, account: { ...acc } };
    }
    this.db.goals = this.db.goals.filter((g) => g.id !== id);
    this.persist();
    return refund;
  }

  async fundGoal(goalId: string, amount: number, fromAccountId: string): Promise<MoneyMovement & { goal: SavingsGoal }> {
    await delay(1000);
    const goal = this.db.goals.find((g) => g.id === goalId);
    if (!goal) throw new BankingError('Goal not found');
    const movement = this.debit(fromAccountId, amount, {
      title: goal.name,
      subtitle: 'Moved to savings goal',
      category: 'investments',
      mode: 'IMPS',
    });
    goal.saved = round2(goal.saved + amount);
    this.persist();
    return { ...movement, goal: { ...goal } };
  }

  async openFixedDeposit(amount: number, months: number, rate: number, fromAccountId: string): Promise<MoneyMovement & { deposit: Account }> {
    await delay(1500);
    const movement = this.debit(fromAccountId, amount, {
      title: 'Fixed Deposit opened',
      subtitle: `${months} months @ ${rate}% p.a.`,
      category: 'investments',
      mode: 'IMPS',
    });
    const maturity = new Date();
    maturity.setMonth(maturity.getMonth() + months);
    const deposit: Account = {
      id: 'acc-fd-' + Date.now().toString(36),
      type: 'fixed-deposit',
      name: `Fixed Deposit · ${months} months`,
      number: '702' + randomDigits(11),
      ifsc: 'NEXA0001024',
      branch: 'Koramangala, Bengaluru',
      balance: amount,
      interestRate: rate,
      openedOn: new Date().toISOString(),
      nominee: this.db.accounts[0]?.nominee ?? '',
      maturityDate: maturity.toISOString(),
      maturityAmount: round2(amount * Math.pow(1 + rate / 400, (months / 12) * 4)),
    };
    this.db.accounts = [...this.db.accounts, deposit];
    this.persist();
    return { ...movement, deposit };
  }

  async updateProfile(profile: UserProfile): Promise<UserProfile> {
    await delay(800);
    this.db.profile = profile;
    this.persist();
    return profile;
  }

  async setBudgets(budgets: Partial<Record<CategoryId, number>>): Promise<void> {
    await delay(300);
    this.db.budgets = budgets;
    this.persist();
  }

  async getNotifications(): Promise<AppNotification[]> {
    return structuredClone(this.db.notifications);
  }

  async addNotification(n: Omit<AppNotification, 'id' | 'time' | 'read'>): Promise<AppNotification> {
    const full: AppNotification = { ...n, id: 'n_' + Date.now().toString(36), time: new Date().toISOString(), read: false };
    this.db.notifications = [full, ...this.db.notifications].slice(0, 40);
    this.persist();
    return full;
  }

  async markNotificationsRead(ids: string[]): Promise<void> {
    this.db.notifications = this.db.notifications.map((n) => (ids.includes(n.id) ? { ...n, read: true } : n));
    this.persist();
  }
}

const round2 = (n: number) => Math.round(n * 100) / 100;
const randomDigits = (n: number) => Array.from({ length: n }, () => Math.floor(Math.random() * 10)).join('');
