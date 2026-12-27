import { Injectable, signal } from '@angular/core';
import { BankingError } from '../api/banking.api';

/** 'set': the account has no MPIN yet (MPIN_NOT_SET). 'reset': forgot it, or it is locked. */
export type MpinSetupMode = 'set' | 'reset';

export interface MpinSetupRequest {
  mode: MpinSetupMode;
  /** Resolves with the new MPIN once the server has saved it. */
  resolve: (pin: string) => void;
  reject: (e: Error) => void;
}

/**
 * Opens the "Set your MPIN" sheet ({@link MpinSetupOutlet}) and waits for it. Http mode only:
 * POST /me/mpin {password, newMpin} both sets a first MPIN and resets a forgotten or locked one.
 * AuthService opens it when a PIN check answers MPIN_NOT_SET; Settings and the MPIN prompt
 * open it for "Forgot MPIN?".
 */
@Injectable({ providedIn: 'root' })
export class MpinSetup {
  readonly request = signal<MpinSetupRequest | null>(null);

  ask(mode: MpinSetupMode): Promise<string> {
    this.request()?.reject(setupCancelled(this.request()!.mode));
    return new Promise<string>((resolve, reject) => {
      this.request.set({
        mode,
        resolve: (pin) => {
          this.request.set(null);
          resolve(pin);
        },
        reject: (e) => {
          this.request.set(null);
          reject(e);
        },
      });
    });
  }
}

export function setupCancelled(mode: MpinSetupMode): BankingError {
  return mode === 'set'
    ? new BankingError('Set an MPIN to continue. Nothing was charged.', 'MPIN_NOT_SET')
    : new BankingError('Your MPIN was not changed.', 'STEP_UP_CANCELLED');
}
