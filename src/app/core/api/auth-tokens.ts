import { Injectable, signal } from '@angular/core';

/**
 * What a step-up MPIN check unlocks (backend/API.md, POST /me/mpin/verify). CARD_CONTROLS is for a
 * PATCH /cards/{id} that loosens the card: unfreeze, a control turned on, a higher daily limit.
 */
export type StepUpPurpose = 'PAYMENT' | 'CARD_REVEAL' | 'CARD_BLOCK' | 'CARD_CONTROLS';

/**
 * Tokens for http mode, held in memory only, never in LocalStorage, so an injected script
 * can't read them from storage. A page reload restores the access token through
 * POST /auth/refresh (HttpOnly cookie).
 */
@Injectable({ providedIn: 'root' })
export class AuthTokens {
  /** Short-lived JWT sent as `Authorization: Bearer …` by authInterceptor. */
  readonly access = signal<string | null>(null);

  private readonly stepUp = new Map<StepUpPurpose, string>();

  /** Kept from a successful MPIN check until the call it guards consumes it. */
  setStepUp(purpose: StepUpPurpose, token: string): void {
    this.stepUp.set(purpose, token);
  }

  /** Single use: returns the token and forgets it. */
  takeStepUp(purpose: StepUpPurpose): string | undefined {
    const token = this.stepUp.get(purpose);
    this.stepUp.delete(purpose);
    return token;
  }

  clear(): void {
    this.access.set(null);
    this.stepUp.clear();
  }
}
