import { ChangeDetectionStrategy, Component, inject, input, output, signal } from '@angular/core';
import { AuthService } from '../../core/services/auth.service';

/** What a screen shows once the server has locked the MPIN (http mode). */
export const MPIN_LOCKED_HINT = 'Too many wrong attempts, so your MPIN is locked. Reset it to carry on.';

/**
 * "Forgot MPIN?" under a screen's own PIN pad. Http mode only (mock mode renders nothing):
 * opens the reset sheet (account password, then a new MPIN), which also clears a lock, and
 * emits the new MPIN so the screen can carry on with it.
 */
@Component({
  selector: 'nx-forgot-mpin',
  template: `
    @if (remote) {
      <button type="button" class="link-btn" [disabled]="busy() || disabled()" (click)="reset()">
        {{ locked() ? 'Reset your MPIN' : 'Forgot MPIN?' }}
      </button>
    }
  `,
  styles: `
    :host {
      display: flex;
      justify-content: center;
    }
    .link-btn {
      font-size: 13px;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ForgotMpin {
  private readonly auth = inject(AuthService);
  protected readonly remote = this.auth.remote;
  /** The MPIN is locked: say "Reset your MPIN" rather than "Forgot MPIN?". */
  readonly locked = input(false);
  readonly disabled = input(false);
  /** The new MPIN, once the server has saved it. */
  readonly pinReset = output<string>();
  protected readonly busy = signal(false);

  protected async reset(): Promise<void> {
    if (this.busy()) return;
    this.busy.set(true);
    try {
      this.pinReset.emit(await this.auth.resetPin());
    } catch {
      // Cancelled, or the sheet already said what went wrong.
    } finally {
      this.busy.set(false);
    }
  }
}
