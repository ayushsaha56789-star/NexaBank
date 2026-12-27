import {
  Account,
  AppNotification,
  BankCard,
  BankSnapshot,
  BillPaymentRequest,
  CardSecrets,
  Biller,
  CategoryId,
  Payee,
  SavingsGoal,
  Transaction,
  TransferRequest,
  UserProfile,
} from '../models/banking.models';

/** Extra fields some API errors carry (backend/API.md). */
export interface BankingErrorDetails {
  /** Seconds until the action may be tried again (ACCOUNT_LOCKED, RESEND_TOO_SOON, RATE_LIMITED…). */
  retryAfter?: number;
  /** MPIN_INVALID, OTP_INVALID. */
  attemptsLeft?: number;
  /** VALIDATION_FAILED: a ready-to-show message per field, e.g. `{ newMpin: '…' }`. */
  fields?: Record<string, string>;
}

/**
 * A failure whose message is safe to show the user as-is (e.g. "Insufficient balance").
 * In http mode it also carries the server's `code` (e.g. EMAIL_TAKEN, MPIN_LOCKED), HTTP status
 * and any {@link BankingErrorDetails}.
 */
export class BankingError extends Error {
  constructor(
    message: string,
    readonly code?: string,
    readonly status?: number,
    readonly details: BankingErrorDetails = {},
  ) {
    super(message);
    this.name = 'BankingError';
  }
}

export interface MoneyMovement {
  transaction: Transaction;
  account: Account;
}

/**
 * Contract between the UI and the banking backend.
 *
 * Two implementations: {@link MockBankingApi} (LocalStorage demo, the default) and
 * {@link HttpBankingApi} (Spring Boot REST, e.g. `transfer` → POST /api/v1/transfers).
 * `API_CONFIG.mode` in api.config.ts picks one. No component needs to change.
 */
export abstract class BankingApi {
  abstract getSnapshot(): Promise<BankSnapshot>;

  abstract transfer(req: TransferRequest): Promise<MoneyMovement>;
  /** Http mode: paying the biller for one of your own NexaBank credit cards also returns that card, with less outstanding. */
  abstract payBill(req: BillPaymentRequest): Promise<MoneyMovement & { biller: Biller; card?: BankCard }>;
  abstract addMoney(accountId: string, amount: number, source: string): Promise<MoneyMovement>;

  abstract savePayee(payee: Payee): Promise<Payee>;
  abstract saveBiller(biller: Biller): Promise<Biller>;

  /**
   * Freeze, controls and daily limit only. Other card changes have their own calls below.
   * Http mode: a change that loosens the card compared with `previous` (unfreeze, a control turned
   * on, a higher daily limit) needs a CARD_CONTROLS MPIN check, which the shared PIN sheet asks for.
   * Tightening needs no PIN. The mock ignores `previous`.
   */
  abstract updateCard(card: BankCard, previous?: BankCard): Promise<BankCard>;
  /** Needs a CARD_REVEAL MPIN check first (http mode). */
  abstract revealCard(cardId: string): Promise<CardSecrets>;
  /** Needs a CARD_BLOCK MPIN check first (http mode). */
  abstract blockCard(cardId: string, reason: string): Promise<BankCard>;
  abstract replaceCard(cardId: string): Promise<BankCard>;
  /** Pay the credit card bill. Needs a PAYMENT MPIN check first (http mode). */
  abstract payCard(cardId: string, amount: number, fromAccountId: string): Promise<MoneyMovement & { card: BankCard; biller?: Biller }>;
  /** Http mode: if the card has a biller, its amount due follows the lower outstanding and comes back too. */
  abstract redeemCard(cardId: string): Promise<{ card: BankCard; value: number; points: number; biller?: Biller }>;

  abstract saveGoal(goal: SavingsGoal): Promise<SavingsGoal>;
  /** Deletes the goal; with `refundTo`, its savings go back to that account first. */
  abstract deleteGoal(id: string, refundTo?: string): Promise<MoneyMovement | null>;
  abstract fundGoal(goalId: string, amount: number, fromAccountId: string): Promise<MoneyMovement & { goal: SavingsGoal }>;
  /** `rate` is what the UI quoted; the server sets the real one (`deposit.interestRate`). */
  abstract openFixedDeposit(amount: number, months: number, rate: number, fromAccountId: string): Promise<MoneyMovement & { deposit: Account }>;

  abstract updateProfile(profile: UserProfile): Promise<UserProfile>;
  abstract setBudgets(budgets: Partial<Record<CategoryId, number>>): Promise<void>;

  abstract getNotifications(): Promise<AppNotification[]>;
  abstract addNotification(n: Omit<AppNotification, 'id' | 'time' | 'read'>): Promise<AppNotification>;
  abstract markNotificationsRead(ids: string[]): Promise<void>;
}
