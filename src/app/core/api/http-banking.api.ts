import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, firstValueFrom } from 'rxjs';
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
  TransferRequest,
  UserProfile,
} from '../models/banking.models';
import { API_CONFIG } from './api.config';
import { BankingApi, BankingError, MoneyMovement } from './banking.api';

/**
 * REST implementation of {@link BankingApi} for the Spring Boot + MySQL backend.
 *
 * Every method maps 1:1 to an endpoint in docs/PROJECT_PLAN.md §6.2 and docs/BACKEND.md.
 * Request and response bodies use the same JSON shapes as the TypeScript models, so the
 * backend DTOs can be generated from `banking.models.ts`.
 *
 * Errors: the backend should answer 4xx with `{ "message": "Insufficient balance in NexaOne Savings." }`.
 * That message is shown to the user as-is (as a {@link BankingError}), exactly like the mock.
 */
@Injectable()
export class HttpBankingApi extends BankingApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_CONFIG).baseUrl;

  getSnapshot(): Promise<BankSnapshot> {
    return this.call(this.http.get<BankSnapshot>(`${this.base}/me/snapshot`));
  }

  transfer(req: TransferRequest): Promise<MoneyMovement> {
    return this.call(this.http.post<MoneyMovement>(`${this.base}/transfers`, req));
  }

  payBill(req: BillPaymentRequest): Promise<MoneyMovement & { biller: Biller }> {
    const { billerId, ...body } = req;
    return this.call(this.http.post<MoneyMovement & { biller: Biller }>(`${this.base}/bills/${enc(billerId)}/pay`, body));
  }

  addMoney(accountId: string, amount: number, source: string): Promise<MoneyMovement> {
    return this.call(this.http.post<MoneyMovement>(`${this.base}/accounts/${enc(accountId)}/add-money`, { amount, source }));
  }

  savePayee(payee: Payee): Promise<Payee> {
    return this.call(this.upsert<Payee>('payees', payee));
  }

  saveBiller(biller: Biller): Promise<Biller> {
    return this.call(this.upsert<Biller>('billers', biller));
  }

  updateCard(card: BankCard): Promise<BankCard> {
    return this.call(this.http.patch<BankCard>(`${this.base}/cards/${enc(card.id)}`, card));
  }

  saveGoal(goal: SavingsGoal): Promise<SavingsGoal> {
    return this.call(this.upsert<SavingsGoal>('goals', goal));
  }

  async deleteGoal(id: string): Promise<void> {
    await this.call(this.http.delete<void>(`${this.base}/goals/${enc(id)}`));
  }

  fundGoal(goalId: string, amount: number, fromAccountId: string): Promise<MoneyMovement & { goal: SavingsGoal }> {
    return this.call(this.http.post<MoneyMovement & { goal: SavingsGoal }>(`${this.base}/goals/${enc(goalId)}/fund`, { amount, fromAccountId }));
  }

  openFixedDeposit(amount: number, months: number, rate: number, fromAccountId: string): Promise<MoneyMovement & { deposit: Account }> {
    return this.call(this.http.post<MoneyMovement & { deposit: Account }>(`${this.base}/deposits`, { amount, months, rate, fromAccountId }));
  }

  updateProfile(profile: UserProfile): Promise<UserProfile> {
    return this.call(this.http.put<UserProfile>(`${this.base}/me/profile`, profile));
  }

  async setBudgets(budgets: Partial<Record<CategoryId, number>>): Promise<void> {
    await this.call(this.http.put<void>(`${this.base}/me/budgets`, budgets));
  }

  addNotification(n: Omit<AppNotification, 'id' | 'time' | 'read'>): Promise<AppNotification> {
    return this.call(this.http.post<AppNotification>(`${this.base}/notifications`, n));
  }

  async markNotificationsRead(ids: string[]): Promise<void> {
    await this.call(this.http.patch<void>(`${this.base}/notifications/read`, { ids }));
  }

  /** New entities have no id yet (or a client-made temporary one): POST. Existing ones: PUT. */
  private upsert<T extends { id: string }>(path: string, entity: T): Observable<T> {
    const isNew = !entity.id || entity.id.startsWith('p-') || entity.id.startsWith('tmp-');
    return isNew
      ? this.http.post<T>(`${this.base}/${path}`, entity)
      : this.http.put<T>(`${this.base}/${path}/${enc(entity.id)}`, entity);
  }

  /** Await an HTTP call and turn server errors into user-facing BankingErrors. */
  private async call<T>(req: Observable<T>): Promise<T> {
    try {
      return await firstValueFrom(req);
    } catch (e) {
      throw toBankingError(e);
    }
  }
}

function enc(id: string): string {
  return encodeURIComponent(id);
}

function toBankingError(e: unknown): Error {
  if (!(e instanceof HttpErrorResponse)) return e instanceof Error ? e : new BankingError('Something went wrong.');
  if (e.status === 0) return new BankingError('We could not reach NexaBank. Check your connection and try again.');
  const message = typeof e.error === 'object' && e.error && 'message' in e.error ? String(e.error.message) : '';
  if (message && e.status < 500) return new BankingError(message);
  if (e.status === 401) return new BankingError('Your session has ended. Please log in again.');
  return new BankingError('NexaBank is having trouble right now. Please try again in a moment.');
}
