import { Injectable, signal } from '@angular/core';
import { StepUpPurpose } from '../api/auth-tokens';
import { BankingError } from '../api/banking.api';

export interface StepUpRequest {
  purpose: StepUpPurpose;
  /** One line under the title, e.g. "Paying ₹1,499 to Tata Power". */
  reason: string;
  resolve: () => void;
  reject: (e: Error) => void;
}

/**
 * Asks for the MPIN when an http-mode call needs a step-up token and the screen did not
 * collect one itself (bill payments, recharges, card bill payments). {@link StepUpOutlet}
 * shows the PIN pad; on success AuthService has stored the token, so the caller can take it.
 * Mock mode never uses this.
 */
@Injectable({ providedIn: 'root' })
export class StepUpPrompt {
  readonly request = signal<StepUpRequest | null>(null);

  ask(purpose: StepUpPurpose, reason: string): Promise<void> {
    this.request()?.reject(cancelled());
    return new Promise<void>((resolve, reject) => {
      this.request.set({
        purpose,
        reason,
        resolve: () => {
          this.request.set(null);
          resolve();
        },
        reject: (e) => {
          this.request.set(null);
          reject(e);
        },
      });
    });
  }
}

export function cancelled(): BankingError {
  return new BankingError('Cancelled. Nothing was charged.', 'STEP_UP_CANCELLED');
}
