import { ChangeDetectionStrategy, Component, ElementRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { BankingError } from '../../core/api/banking.api';
import { AuthService } from '../../core/services/auth.service';
import { BankStore } from '../../core/services/bank.store';
import { MpinSetup, setupCancelled } from '../../core/services/mpin-setup.service';
import { ToastService } from '../../core/services/toast.service';
import { Icon } from './icon';
import { Modal } from './modal';
import { PinPad } from './pin-pad';

type Step = 'password' | 'new' | 'confirm';

/** Repeated digits (1111) or straight runs (1234, 9876). Same rule as Settings → Change MPIN. */
export const isWeakPin = (pin: string) => /^(\d)\1{3}$/.test(pin) || '0123456789'.includes(pin) || '9876543210'.includes(pin);

/**
 * The sheet behind {@link MpinSetup}: account password, then a new MPIN twice, then
 * POST /me/mpin. Lives once in the root component, so a payment that hits MPIN_NOT_SET
 * can set one up and carry on.
 */
@Component({
  selector: 'nx-mpin-setup-outlet',
  imports: [Icon, Modal, PinPad],
  template: `
    <nx-modal [open]="open()" (openChange)="!$event && cancel()" [title]="title()" [subtitle]="subtitle()" icon="key-round" size="sm" [closable]="!busy()">
      <div class="body">
        @switch (step()) {
          @case ('password') {
            <form class="field" (submit)="$event.preventDefault(); toPin()">
              <label for="mpin-setup-pass">Your NexaBank password</label>
              <div class="input-wrap">
                <nx-icon name="lock" [size]="18" />
                <input
                  #pass
                  id="mpin-setup-pass"
                  class="input has-suffix"
                  [type]="showPassword() ? 'text' : 'password'"
                  autocomplete="current-password"
                  [value]="password()"
                  (input)="password.set(pass.value); error.set('')"
                  [class.invalid]="!!error()"
                />
                <button type="button" class="icon-btn sm suffix" (click)="showPassword.update((v) => !v)" [attr.aria-label]="showPassword() ? 'Hide password' : 'Show password'">
                  <nx-icon [name]="showPassword() ? 'eye-off' : 'eye'" [size]="18" />
                </button>
              </div>
              <span class="hint">The one you sign in with. We check it before saving your new MPIN.</span>
              <button class="btn btn-primary btn-block" type="submit" [disabled]="!password()">Continue</button>
            </form>
          }
          @case ('new') {
            <nx-pin-pad [length]="4" [busy]="busy()" (completed)="onPin($event)" label="Choose a 4-digit MPIN" />
            <p class="subtle sm">Avoid birthdays and patterns like 1111 or 1234.</p>
          }
          @case ('confirm') {
            <nx-pin-pad [length]="4" [busy]="busy()" (completed)="onPin($event)" label="Enter the new MPIN again" />
          }
        }
        @if (error()) {
          <p class="err" role="alert"><nx-icon name="circle-alert" [size]="14" /> {{ error() }}</p>
        }
        @if (busy()) {
          <p class="busy"><span class="spinner"></span> Saving your MPIN…</p>
        }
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
    form.field {
      width: 100%;
    }
    .input.has-suffix {
      padding-right: 48px;
    }
    .input-wrap .suffix {
      right: 7px;
    }
    form .btn {
      margin-top: 6px;
    }
    .subtle {
      margin: 0;
      text-align: center;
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
export class MpinSetupOutlet {
  private readonly setup = inject(MpinSetup);
  private readonly auth = inject(AuthService);
  private readonly store = inject(BankStore);
  private readonly toast = inject(ToastService);
  private readonly pad = viewChild(PinPad);
  private readonly padEl = viewChild(PinPad, { read: ElementRef });

  protected readonly req = this.setup.request;
  protected readonly open = computed(() => !!this.req());
  protected readonly step = signal<Step>('password');
  protected readonly password = signal('');
  protected readonly showPassword = signal(false);
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  private newPin = '';

  protected readonly title = computed(() => (this.req()?.mode === 'reset' ? 'Reset your MPIN' : 'Set your MPIN'));
  protected readonly subtitle = computed(() => {
    const s = this.step();
    if (s === 'password') return this.req()?.mode === 'reset' ? 'Forgot it, or locked out? Confirm it’s you to choose a new one.' : 'You need a 4-digit MPIN to pay and manage your cards.';
    return s === 'new' ? 'Step 2 of 3' : 'Step 3 of 3';
  });

  constructor() {
    effect(() => {
      if (!this.req()) return;
      untracked(() => {
        this.step.set('password');
        this.password.set('');
        this.showPassword.set(false);
        this.busy.set(false);
        this.error.set('');
        this.newPin = '';
      });
      this.focusSoon();
    });
  }

  protected cancel(): void {
    const req = this.req();
    if (req && !this.busy()) req.reject(setupCancelled(req.mode));
  }

  protected toPin(): void {
    if (!this.password()) return;
    this.error.set('');
    this.go('new');
  }

  protected async onPin(pin: string): Promise<void> {
    const req = this.req();
    if (!req || this.busy()) return;
    if (this.step() === 'new') {
      if (isWeakPin(pin)) {
        this.pad()?.reject();
        this.error.set('Too easy to guess. Avoid repeated or sequential digits.');
        return;
      }
      this.newPin = pin;
      this.error.set('');
      this.go('confirm');
      return;
    }
    if (pin !== this.newPin) {
      this.pad()?.reject();
      this.error.set('The PINs don’t match. Choose your new MPIN again.');
      this.newPin = '';
      this.go('new');
      return;
    }
    this.busy.set(true);
    try {
      await this.auth.setPin(this.password(), pin);
    } catch (e) {
      this.busy.set(false);
      const err = e as Error;
      const code = err instanceof BankingError ? err.code : undefined;
      if (code === 'PASSWORD_INVALID') {
        this.error.set(err.message);
        this.go('password');
      } else if (code === 'VALIDATION_FAILED') {
        this.error.set((err as BankingError).details.fields?.['newMpin'] ?? err.message);
        this.newPin = '';
        this.go('new');
      } else if (code === 'ACCOUNT_LOCKED' || code === 'ACCOUNT_DISABLED') {
        // Nothing more can be tried here; the screen that asked shows the message.
        this.toast.error('MPIN not changed', err.message);
        req.reject(err);
      } else {
        this.pad()?.reject();
        this.error.set(err.message);
      }
      return;
    }
    this.busy.set(false);
    const reset = req.mode === 'reset';
    this.toast.success(reset ? 'MPIN reset' : 'MPIN set', 'Use it for payments and card controls.');
    // Security notices come from the server; this refreshes the bell.
    void this.store.notify({ kind: 'security', title: reset ? 'MPIN reset' : 'MPIN set', body: 'Your NexaBank MPIN was saved.', link: '/app/settings?section=security' });
    this.password.set('');
    req.resolve(pin);
  }

  private go(step: Step): void {
    this.step.set(step);
    this.focusSoon();
  }

  /** After the modal's own dialog focus (30ms): the password box, or the PIN pad. */
  private focusSoon(): void {
    setTimeout(() => {
      const el = this.step() === 'password' ? document.getElementById('mpin-setup-pass') : (this.padEl()?.nativeElement as HTMLElement | undefined);
      el?.focus({ preventScroll: true });
    }, 120);
  }
}
