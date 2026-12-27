import { ChangeDetectionStrategy, Component, ElementRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { BankingError } from '../../core/api/banking.api';
import { AuthService, PinCheck } from '../../core/services/auth.service';
import { StepUpPrompt, cancelled } from '../../core/services/step-up.service';
import { Icon } from './icon';
import { Modal } from './modal';
import { PinPad } from './pin-pad';

/**
 * The MPIN sheet behind {@link StepUpPrompt}. Lives once in the root component, next to the
 * toasts, so any http-mode payment can ask for the PIN without its screen building a PIN step.
 */
@Component({
  selector: 'nx-step-up-outlet',
  imports: [Icon, Modal, PinPad],
  template: `
    <nx-modal
      [open]="open()"
      (openChange)="!$event && cancel()"
      title="Confirm with your MPIN"
      [subtitle]="req()?.reason ?? ''"
      icon="lock-keyhole"
      size="sm"
      [closable]="!busy()"
    >
      <div class="body">
        <nx-pin-pad [length]="4" [busy]="busy()" (completed)="onPin($event)" label="4-digit PIN" />
        @if (error()) {
          <p class="err" role="alert"><nx-icon name="circle-alert" [size]="14" /> {{ error() }}</p>
        }
        @if (busy()) {
          <p class="busy"><span class="spinner"></span> Checking…</p>
        }
        <button type="button" class="link-btn sm" [disabled]="busy()" (click)="forgot()">{{ locked() ? 'Reset your MPIN' : 'Forgot MPIN?' }}</button>
        <div class="callout brand"><nx-icon name="key-round" [size]="16" /><span>Demo MPIN: <b>{{ hint }}</b>. Never share your real PIN with anyone.</span></div>
      </div>
    </nx-modal>
  `,
  styles: `
    .body {
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 14px;
    }
    .callout {
      width: 100%;
    }
    .err,
    .busy {
      display: flex;
      align-items: center;
      gap: 6px;
      margin: 0;
      font-size: 13px;
    }
    .err {
      color: var(--neg);
    }
    .busy {
      font-weight: 600;
      color: var(--brand);
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StepUpOutlet {
  private readonly prompt = inject(StepUpPrompt);
  private readonly auth = inject(AuthService);
  private readonly pad = viewChild(PinPad);
  private readonly padEl = viewChild(PinPad, { read: ElementRef });

  protected readonly req = this.prompt.request;
  protected readonly open = computed(() => !!this.req());
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  /** 423 MPIN_LOCKED: only a reset (password + new MPIN) unlocks it before the timeout. */
  protected readonly locked = signal(false);
  protected readonly hint = this.auth.pinHint();

  constructor() {
    effect(() => {
      if (!this.req()) return;
      this.error.set('');
      this.busy.set(false);
      this.locked.set(false);
      // The pad outlives the sheet, so drop the PIN typed for the previous request.
      untracked(() => this.pad()?.clear());
      setTimeout(() => (this.padEl()?.nativeElement as HTMLElement | undefined)?.focus(), 80);
    });
  }

  protected cancel(): void {
    if (!this.busy()) this.req()?.reject(cancelled());
  }

  /** Reset the MPIN with the account password, then use the new one for this request. */
  protected async forgot(): Promise<void> {
    let pin: string;
    try {
      pin = await this.auth.resetPin();
    } catch {
      return; // Cancelled or refused: the setup sheet already said why. Stay on this sheet.
    }
    this.locked.set(false);
    this.error.set('');
    await this.onPin(pin);
  }

  protected async onPin(pin: string): Promise<void> {
    const req = this.req();
    if (!req || this.busy()) return;
    this.busy.set(true);
    let check: PinCheck;
    try {
      check = await this.auth.verifyPin(pin, req.purpose);
    } catch (e) {
      this.busy.set(false);
      if (e instanceof BankingError && e.code === 'MPIN_LOCKED') {
        // Stay open: "Reset your MPIN" can unlock it.
        this.pad()?.reject();
        this.locked.set(true);
        this.error.set(e.message);
        return;
      }
      // Network down, MPIN setup cancelled…: nothing more to try here.
      req.reject(e as Error);
      return;
    }
    this.busy.set(false);
    if (check.ok) {
      req.resolve();
      return;
    }
    this.pad()?.reject();
    const left = check.attemptsLeft ?? 0;
    this.error.set(left > 0 ? `Incorrect PIN. ${left} ${left === 1 ? 'attempt' : 'attempts'} left.` : 'Incorrect PIN.');
  }
}
