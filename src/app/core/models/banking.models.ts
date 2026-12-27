/**
 * Domain models. These mirror the DTOs a Spring Boot backend would expose,
 * so swapping the mock API for an HTTP implementation needs no UI changes.
 */

export type ISODate = string;

export interface UserProfile {
  id: string;
  customerId: string;
  firstName: string;
  lastName: string;
  email: string;
  /** Http mode: masked by the server, e.g. "+91 ••••• •0000". */
  phone: string;
  /** Absent in http mode until KYC is done. */
  dob?: ISODate;
  /** Http mode: always masked by the server, e.g. "ABCXXXX34F". Absent until KYC is done. */
  pan?: string;
  address: string;
  city: string;
  upiId: string;
  kycStatus: 'verified' | 'pending';
  memberSince: ISODate;
  tier: 'Classic' | 'Premier' | 'Private';
}

export type AccountType = 'savings' | 'salary' | 'fixed-deposit' | 'current';

export interface Account {
  id: string;
  type: AccountType;
  name: string;
  number: string;
  ifsc: string;
  branch: string;
  balance: number;
  interestRate: number;
  openedOn: ISODate;
  nominee: string;
  maturityDate?: ISODate;
  maturityAmount?: number;
  primary?: boolean;
}

export type CategoryId =
  | 'food'
  | 'groceries'
  | 'shopping'
  | 'travel'
  | 'bills'
  | 'entertainment'
  | 'rent'
  | 'investments'
  | 'health'
  | 'fuel'
  | 'transfers'
  | 'income';

export interface Category {
  id: CategoryId;
  label: string;
  icon: string;
}

export type TxnMode = 'UPI' | 'IMPS' | 'NEFT' | 'RTGS' | 'Card' | 'Auto-debit' | 'ATM';
export type TxnStatus = 'success' | 'pending' | 'failed';

export interface Transaction {
  id: string;
  date: ISODate;
  title: string;
  subtitle: string;
  category: CategoryId;
  amount: number;
  type: 'credit' | 'debit';
  mode: TxnMode;
  status: TxnStatus;
  accountId: string;
  reference: string;
  balanceAfter?: number;
  note?: string;
}

export interface Payee {
  id: string;
  name: string;
  nickname?: string;
  bank: string;
  accountNumber: string;
  ifsc: string;
  upiId?: string;
  favourite?: boolean;
  lastPaid?: ISODate;
}

export type CardNetwork = 'visa' | 'rupay' | 'mastercard';

export interface CardControls {
  online: boolean;
  international: boolean;
  contactless: boolean;
  atm: boolean;
}

export interface BankCard {
  id: string;
  kind: 'credit' | 'debit' | 'virtual';
  name: string;
  network: CardNetwork;
  last4: string;
  holder: string;
  expiry: string;
  cvv: string;
  theme: 'aurora' | 'obsidian' | 'mint';
  limit: number;
  used: number;
  dailyLimit: number;
  rewardPoints?: number;
  dueDate?: ISODate;
  minDue?: number;
  frozen: boolean;
  controls: CardControls;
  linkedAccountId?: string;
  /** Blocked cards (lost, stolen…) stay blocked until a replacement is activated. */
  status?: 'active' | 'blocked';
  blockedReason?: string;
  blockedOn?: ISODate;
}

/** Full card details, returned only after an MPIN check (POST /cards/{id}/reveal). */
export interface CardSecrets {
  number: string;
  cvv: string;
  expiry: string;
}

/** Value of one reward point when redeemed as statement credit, and the fewest points that can be redeemed. */
export const REWARD_POINT_VALUE = 0.25;
export const MIN_REDEEM_POINTS = 500;

export type BillCategoryId =
  | 'electricity'
  | 'mobile'
  | 'broadband'
  | 'dth'
  | 'gas'
  | 'water'
  | 'insurance'
  | 'fastag'
  | 'credit-card'
  | 'education';

export interface BillCategory {
  id: BillCategoryId;
  label: string;
  icon: string;
}

export interface Biller {
  id: string;
  category: BillCategoryId;
  provider: string;
  consumerNumber: string;
  nickname: string;
  amountDue: number;
  dueDate: ISODate;
  status: 'due' | 'overdue' | 'paid';
  autopay: boolean;
}

export interface SavingsGoal {
  id: string;
  name: string;
  icon: string;
  target: number;
  saved: number;
  targetDate: ISODate;
  theme: 'violet' | 'mint' | 'sunset' | 'ocean' | 'gold';
  monthly: number;
  createdOn: ISODate;
}

export interface UpiContact {
  id: string;
  name: string;
  upiId: string;
  hue: number;
}

export type NotificationKind = 'credit' | 'debit' | 'security' | 'offer' | 'reminder' | 'info';

export interface AppNotification {
  id: string;
  kind: NotificationKind;
  title: string;
  body: string;
  time: ISODate;
  read: boolean;
  link?: string;
}

export interface TransferRequest {
  fromAccountId: string;
  payee: Payee;
  amount: number;
  mode: 'IMPS' | 'NEFT' | 'RTGS' | 'UPI';
  note?: string;
}

export interface BillPaymentRequest {
  billerId: string;
  amount: number;
  fromAccountId: string;
}

/** A full snapshot of the customer's banking data (one GET on a real backend). */
export interface BankSnapshot {
  profile: UserProfile;
  accounts: Account[];
  transactions: Transaction[];
  payees: Payee[];
  cards: BankCard[];
  billers: Biller[];
  goals: SavingsGoal[];
  upiContacts: UpiContact[];
  notifications: AppNotification[];
  budgets: Partial<Record<CategoryId, number>>;
}
