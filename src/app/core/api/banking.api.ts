import {
  Account,
  AppNotification,
  BankCard,
  BankSnapshot,
  BillPaymentRequest,
  Biller,
  CategoryId,
  Payee,
  SavingsGoal,
  Transaction,
  TransferRequest,
  UserProfile,
} from '../models/banking.models';

/** A failure whose message is safe to show the user as-is (e.g. "Insufficient balance"). */
export class BankingError extends Error {}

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
  abstract payBill(req: BillPaymentRequest): Promise<MoneyMovement & { biller: Biller }>;
  abstract addMoney(accountId: string, amount: number, source: string): Promise<MoneyMovement>;

  abstract savePayee(payee: Payee): Promise<Payee>;
  abstract saveBiller(biller: Biller): Promise<Biller>;
  abstract updateCard(card: BankCard): Promise<BankCard>;

  abstract saveGoal(goal: SavingsGoal): Promise<SavingsGoal>;
  abstract deleteGoal(id: string): Promise<void>;
  abstract fundGoal(goalId: string, amount: number, fromAccountId: string): Promise<MoneyMovement & { goal: SavingsGoal }>;
  abstract openFixedDeposit(amount: number, months: number, rate: number, fromAccountId: string): Promise<MoneyMovement & { deposit: Account }>;

  abstract updateProfile(profile: UserProfile): Promise<UserProfile>;
  abstract setBudgets(budgets: Partial<Record<CategoryId, number>>): Promise<void>;

  abstract addNotification(n: Omit<AppNotification, 'id' | 'time' | 'read'>): Promise<AppNotification>;
  abstract markNotificationsRead(ids: string[]): Promise<void>;
}
