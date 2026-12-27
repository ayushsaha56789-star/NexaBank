import { HttpClient, HttpErrorResponse, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, firstValueFrom } from 'rxjs';
import {
  Account,
  AppNotification,
  BankCard,
  BankSnapshot,
  BillPaymentRequest,
  Biller,
  CardControls,
  CardSecrets,
  CategoryId,
  Payee,
  SavingsGoal,
  TransferRequest,
  UserProfile,
} from '../models/banking.models';
import { StepUpPrompt } from '../services/step-up.service';
import { formatINR } from '../../shared/pipes/inr.pipe';
import { API_CONFIG } from './api.config';
import { AuthTokens, StepUpPurpose } from './auth-tokens';
import { BankingApi, BankingError, BankingErrorDetails, MoneyMovement } from './banking.api';

/**
 * REST implementation of {@link BankingApi} for the Spring Boot + MySQL backend.
 * The endpoints and body shapes follow backend/API.md.
 *
 * - Every call that moves money sends a fresh `Idempotency-Key`, so a retried request
 *   (e.g. after the interceptor refreshes an expired token) is never charged twice.
 * - Payments, card reveal and card block also need `X-Step-Up-Token` from an MPIN check.
 *   Screens with their own PIN step (transfers, UPI, cards) get it before calling; otherwise
 *   {@link StepUpPrompt} asks for the PIN here.
 * - Errors: 4xx bodies are `{ message, code }`; the message is shown as-is in a
 *   {@link BankingError}, exactly like the mock.
 */
@Injectable()
export class HttpBankingApi extends BankingApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_CONFIG).baseUrl;
  private readonly tokens = inject(AuthTokens);
  private readonly prompt = inject(StepUpPrompt);

  getSnapshot(): Promise<BankSnapshot> {
    return this.call(this.http.get<BankSnapshot>(`${this.base}/me/snapshot`));
  }

  // ── Money ──

  async transfer(req: TransferRequest): Promise<MoneyMovement> {
    const { payee, fromAccountId, amount, mode, note } = req;
    let body: Record<string, unknown>;
    if (mode === 'UPI') {
      body = { fromAccountId, amount, mode, note, upiId: payee.upiId, payeeName: payee.name };
    } else {
      // Bank transfers go to a saved payee only.
      const payeeId = isServerId(payee.id, 'pay_') ? payee.id : (await this.savePayee(payee)).id;
      body = { fromAccountId, amount, mode, note, payeeId };
    }
    return this.guarded('PAYMENT', `Paying ${formatINR(amount)} to ${payee.name}`, (headers) =>
      this.http.post<MoneyMovement>(`${this.base}/transfers`, body, { headers }),
    );
  }

  payBill(req: BillPaymentRequest): Promise<MoneyMovement & { biller: Biller; card?: BankCard }> {
    const { billerId, amount, fromAccountId } = req;
    return this.guarded('PAYMENT', `Paying ${formatINR(amount)} for this bill`, (headers) =>
      this.http.post<MoneyMovement & { biller: Biller; card?: BankCard }>(`${this.base}/bills/${enc(billerId)}/pay`, { amount, fromAccountId }, { headers }),
    );
  }

  addMoney(accountId: string, amount: number, source: string): Promise<MoneyMovement> {
    return this.call(this.http.post<MoneyMovement>(`${this.base}/accounts/${enc(accountId)}/add-money`, { amount, source }, { headers: idempotent() }));
  }

  // ── Payees & billers ──

  savePayee(payee: Payee): Promise<Payee> {
    if (isServerId(payee.id, 'pay_')) {
      return this.call(this.http.put<Payee>(`${this.base}/payees/${enc(payee.id)}`, { nickname: payee.nickname, favourite: !!payee.favourite }));
    }
    const { name, bank, accountNumber, ifsc, upiId, nickname, favourite } = payee;
    return this.call(this.http.post<Payee>(`${this.base}/payees`, { name, bank, accountNumber, ifsc, upiId, nickname, favourite: !!favourite }));
  }

  saveBiller(biller: Biller): Promise<Biller> {
    if (isServerId(biller.id, 'bil_')) {
      return this.call(this.http.put<Biller>(`${this.base}/billers/${enc(biller.id)}`, { nickname: biller.nickname, autopay: biller.autopay }));
    }
    const { category, provider, consumerNumber, nickname, autopay } = biller;
    return this.call(this.http.post<Biller>(`${this.base}/billers`, { category, provider, consumerNumber, nickname, autopay }));
  }

  // ── Cards ──

  async updateCard(card: BankCard, previous?: BankCard): Promise<BankCard> {
    const { frozen, controls, dailyLimit } = card;
    const send = (headers?: HttpHeaders) => this.http.patch<BankCard>(`${this.base}/cards/${enc(card.id)}`, { frozen, controls, dailyLimit }, { headers });
    const reason = previous && loosening(previous, card);
    if (reason) return this.guarded('CARD_CONTROLS', reason, send, false);
    try {
      return await this.call(send());
    } catch (e) {
      // The server decides what needs a PIN; if it wants one for a change we didn't flag, ask then.
      if (!(e instanceof BankingError) || e.code !== 'STEP_UP_REQUIRED') throw e;
      return this.guarded('CARD_CONTROLS', `Changing ${card.name} ••${card.last4}`, send, false);
    }
  }

  revealCard(cardId: string): Promise<CardSecrets> {
    return this.guarded(
      'CARD_REVEAL',
      'Enter your PIN to see the card number and CVV',
      (headers) => this.http.post<CardSecrets>(`${this.base}/cards/${enc(cardId)}/reveal`, {}, { headers }),
      false,
    );
  }

  blockCard(cardId: string, reason: string): Promise<BankCard> {
    return this.guarded(
      'CARD_BLOCK',
      'Enter your PIN to block this card for good',
      (headers) => this.http.post<BankCard>(`${this.base}/cards/${enc(cardId)}/block`, { reason }, { headers }),
      false,
    );
  }

  replaceCard(cardId: string): Promise<BankCard> {
    return this.call(this.http.post<BankCard>(`${this.base}/cards/${enc(cardId)}/replace`, {}));
  }

  payCard(cardId: string, amount: number, fromAccountId: string): Promise<MoneyMovement & { card: BankCard; biller?: Biller }> {
    return this.guarded('PAYMENT', `Paying ${formatINR(amount)} towards your card bill`, (headers) =>
      this.http.post<MoneyMovement & { card: BankCard; biller?: Biller }>(`${this.base}/cards/${enc(cardId)}/pay`, { amount, fromAccountId }, { headers }),
    );
  }

  redeemCard(cardId: string): Promise<{ card: BankCard; value: number; points: number; biller?: Biller }> {
    return this.call(this.http.post<{ card: BankCard; value: number; points: number; biller?: Biller }>(`${this.base}/cards/${enc(cardId)}/redeem`, {}, { headers: idempotent() }));
  }

  // ── Savings ──

  saveGoal(goal: SavingsGoal): Promise<SavingsGoal> {
    // `saved` only changes through fundGoal; the server ignores it here.
    const { name, icon, target, targetDate, theme, monthly } = goal;
    const body = { name, icon, target, targetDate, theme, monthly };
    return this.call(
      isServerId(goal.id, 'gol_')
        ? this.http.put<SavingsGoal>(`${this.base}/goals/${enc(goal.id)}`, body)
        : this.http.post<SavingsGoal>(`${this.base}/goals`, body),
    );
  }

  async deleteGoal(id: string, refundTo?: string): Promise<MoneyMovement | null> {
    const params = refundTo ? new HttpParams().set('refundTo', refundTo) : undefined;
    const res = await this.call(this.http.delete<{ refund: MoneyMovement | null } | null>(`${this.base}/goals/${enc(id)}`, { params, headers: idempotent() }));
    return res?.refund ?? null;
  }

  fundGoal(goalId: string, amount: number, fromAccountId: string): Promise<MoneyMovement & { goal: SavingsGoal }> {
    return this.call(
      this.http.post<MoneyMovement & { goal: SavingsGoal }>(`${this.base}/goals/${enc(goalId)}/fund`, { amount, fromAccountId }, { headers: idempotent() }),
    );
  }

  openFixedDeposit(amount: number, months: number, _rate: number, fromAccountId: string): Promise<MoneyMovement & { deposit: Account }> {
    // The server applies its own rate card; the UI's figure was only a quote.
    return this.call(this.http.post<MoneyMovement & { deposit: Account }>(`${this.base}/deposits`, { amount, months, fromAccountId }, { headers: idempotent() }));
  }

  // ── Profile & settings ──

  updateProfile(profile: UserProfile): Promise<UserProfile> {
    // Name, PAN, date of birth, email and phone are KYC-locked on the server.
    return this.call(this.http.put<UserProfile>(`${this.base}/me/profile`, { address: profile.address, city: profile.city }));
  }

  async setBudgets(budgets: Partial<Record<CategoryId, number>>): Promise<void> {
    await this.call(this.http.put<void>(`${this.base}/me/budgets`, budgets));
  }

  // ── Notifications ──

  getNotifications(): Promise<AppNotification[]> {
    return this.call(this.http.get<AppNotification[]>(`${this.base}/notifications`));
  }

  addNotification(n: Omit<AppNotification, 'id' | 'time' | 'read'>): Promise<AppNotification> {
    const { kind, title, body, link } = n;
    return this.call(this.http.post<AppNotification>(`${this.base}/notifications`, { kind, title, body, link }));
  }

  async markNotificationsRead(ids: string[]): Promise<void> {
    await this.call(this.http.patch<void>(`${this.base}/notifications/read`, { ids }));
  }

  // ── Internals ──

  /**
   * A call that needs an MPIN step-up token. Uses the one the screen just collected, or asks
   * for the PIN. If the token was refused (it expires after 2 minutes), asks once more.
   */
  private async guarded<T>(purpose: StepUpPurpose, reason: string, send: (headers: HttpHeaders) => Observable<T>, moneyMoving = true): Promise<T> {
    let token = this.tokens.takeStepUp(purpose);
    for (let attempt = 0; ; attempt++) {
      if (!token) {
        await this.prompt.ask(purpose, reason);
        token = this.tokens.takeStepUp(purpose);
        if (!token) throw new BankingError('We couldn’t confirm your PIN. Please try again.', 'STEP_UP_REQUIRED');
      }
      let headers = new HttpHeaders({ 'X-Step-Up-Token': token });
      if (moneyMoving) headers = headers.set('Idempotency-Key', uuid());
      try {
        return await settle(send(headers));
      } catch (err) {
        if (attempt === 0 && err instanceof BankingError && err.code === 'STEP_UP_REQUIRED') {
          token = undefined;
          continue;
        }
        throw err;
      }
    }
  }

  /** Await an HTTP call and turn server errors into user-facing BankingErrors. */
  private call<T>(req: Observable<T>): Promise<T> {
    return settle(req);
  }
}

/**
 * Await an HTTP call; failures become {@link BankingError}s. 409 REQUEST_IN_PROGRESS means the
 * same Idempotency-Key is still being processed (e.g. a double tap), so wait and send the very
 * same request again (HttpClient observables resend with the same headers) for its result.
 */
export async function settle<T>(req: Observable<T>): Promise<T> {
  for (let attempt = 0; ; attempt++) {
    try {
      return await firstValueFrom(req);
    } catch (e) {
      const err = toBankingError(e);
      if (attempt < 3 && err instanceof BankingError && err.code === 'REQUEST_IN_PROGRESS') {
        await new Promise((r) => setTimeout(r, 800 * (attempt + 1)));
        continue;
      }
      throw err;
    }
  }
}

/** Ids the server made carry its prefix (pay_, bil_, gol_…). Anything else is a new, client-made draft. */
function isServerId(id: string | undefined, prefix: string): id is string {
  return !!id && id.startsWith(prefix);
}

const CONTROL_NAMES: Record<keyof CardControls, string> = {
  online: 'online payments',
  international: 'international use',
  contactless: 'tap to pay',
  atm: 'ATM withdrawals',
};

/**
 * What `next` loosens compared with `prev`, as the PIN sheet's reason line, or null if nothing is
 * loosened: unfreezing, turning a control on or raising the daily limit (the CARD_CONTROLS rule).
 */
function loosening(prev: BankCard, next: BankCard): string | null {
  const card = `${next.name} ••${next.last4}`;
  const on = (Object.keys(CONTROL_NAMES) as (keyof CardControls)[]).filter((k) => next.controls[k] && !prev.controls[k]);
  const found = [
    prev.frozen && !next.frozen ? `Unfreezing ${card}` : '',
    on.length === 1 ? `Turning on ${CONTROL_NAMES[on[0]]} for ${card}` : on.length ? `Turning on card controls for ${card}` : '',
    next.dailyLimit > prev.dailyLimit ? `Raising the daily limit on ${card} to ${formatINR(next.dailyLimit, { decimals: false })}` : '',
  ].filter(Boolean);
  if (!found.length) return null;
  return found.length === 1 ? found[0] : `Changing the controls on ${card}`;
}

function idempotent(): HttpHeaders {
  return new HttpHeaders({ 'Idempotency-Key': uuid() });
}

function uuid(): string {
  const c = globalThis.crypto;
  // randomUUID needs a secure context (https or localhost); getRandomValues works everywhere.
  if (typeof c.randomUUID === 'function') return c.randomUUID();
  const b = c.getRandomValues(new Uint8Array(16));
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

function enc(id: string): string {
  return encodeURIComponent(id);
}

/** Turn an HttpClient failure into a {@link BankingError} with a message fit to show the user. */
export function toBankingError(e: unknown): Error {
  if (!(e instanceof HttpErrorResponse)) return e instanceof Error ? e : new BankingError('Something went wrong.');
  if (e.status === 0) return new BankingError('We could not reach NexaBank. Check your connection and try again.', 'NETWORK', 0);
  const body = typeof e.error === 'object' && e.error ? (e.error as Record<string, unknown>) : {};
  const message = typeof body['message'] === 'string' ? body['message'] : '';
  const code = typeof body['code'] === 'string' ? body['code'] : undefined;
  if (message && e.status < 500) return new BankingError(message, code, e.status, detailsOf(body));
  if (e.status === 401) return new BankingError('Your session has ended. Please log in again.', code, 401);
  const ref = typeof body['requestId'] === 'string' ? ` (reference ${body['requestId']})` : '';
  return new BankingError(`NexaBank is having trouble right now. Please try again in a moment${ref}.`, code ?? 'INTERNAL', e.status);
}

function detailsOf(body: Record<string, unknown>): BankingErrorDetails {
  const num = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) ? v : undefined);
  const raw = body['fields'];
  const fields =
    raw && typeof raw === 'object'
      ? Object.fromEntries(Object.entries(raw as Record<string, unknown>).filter((kv): kv is [string, string] => typeof kv[1] === 'string'))
      : undefined;
  return { retryAfter: num(body['retryAfter']), attemptsLeft: num(body['attemptsLeft']), fields };
}
