import { ChangeDetectionStrategy, Component, computed, input, signal } from '@angular/core';
import { BankCard, CardSecrets } from '../../core/models/banking.models';
import { Icon } from './icon';

let chipSeq = 0;

/** Luhn checksum: true when the number would pass a real card-number check. */
function passesLuhn(num: string): boolean {
  let sum = 0;
  for (let i = 0; i < num.length; i++) {
    let d = Number(num[num.length - 1 - i]);
    if (i % 2 === 1) d = d * 2 > 9 ? d * 2 - 9 : d * 2;
    sum += d;
  }
  return sum % 10 === 0;
}

/**
 * Deterministic 16-digit demo number derived from the card's last 4 digits.
 * It is forced to FAIL the Luhn check, so it can never be a valid real card number.
 */
export function demoCardNumber(c: Pick<BankCard, 'network' | 'last4'>): string {
  const prefix = c.network === 'visa' ? '4' : c.network === 'rupay' ? '6' : '5';
  let seed = Number(c.last4);
  const middle = Array.from({ length: 11 }, () => ((seed = (seed * 9301 + 49297) % 233280), seed % 10));
  let num = prefix + middle.join('') + c.last4;
  if (passesLuhn(num)) {
    // Changing any single digit always changes the Luhn sum, so this breaks validity.
    middle[10] = (middle[10] + 1) % 10;
    num = prefix + middle.join('') + c.last4;
  }
  return num;
}

/** Photoreal-ish payment card with 3D tilt, glare, flip and freeze states. */
@Component({
  selector: 'nx-bank-card',
  imports: [Icon],
  template: `
    <div
      class="scene"
      (pointermove)="onMove($event)"
      (pointerleave)="reset()"
      [style.--rx]="rx() + 'deg'"
      [style.--ry]="ry() + 'deg'"
      [style.--gx]="gx() + '%'"
      [style.--gy]="gy() + '%'"
    >
      <div class="card3d" [class.flipped]="flipped()">
        <!-- Front -->
        <div class="face front" [class]="'theme-' + card().theme" [class.frozen]="card().frozen">
          <div class="mesh"></div>
          <div class="glare"></div>
          <div class="top">
            <div class="brand">
              <svg viewBox="0 0 40 40" width="22" height="22"><path d="M12 28V12l16 16V12" fill="none" stroke="currentColor" stroke-width="4" stroke-linecap="round" stroke-linejoin="round"/></svg>
              <span>NexaBank</span>
            </div>
            <span class="kind">{{ kindLabel() }}</span>
          </div>
          <div class="mid">
            <svg class="emv" viewBox="0 0 46 34" width="42" height="31">
              <defs>
                <linearGradient [attr.id]="chipId" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#f6e3a8"/><stop offset=".5" stop-color="#d6ae5c"/><stop offset="1" stop-color="#a77f32"/></linearGradient>
              </defs>
              <rect x=".5" y=".5" width="45" height="33" rx="7" [attr.fill]="'url(#' + chipId + ')'" stroke="rgba(0,0,0,.2)"/>
              <path d="M0 12h14M0 22h14M32 12h14M32 22h14M14 0v34M32 0v34M14 17h18" stroke="rgba(90,60,10,.45)" stroke-width="1.2" fill="none"/>
            </svg>
            <nx-icon name="nfc" [size]="24" class="nfc" />
          </div>
          <div class="number num">
            @for (g of groups(); track $index) {
              <span>{{ g }}</span>
            }
          </div>
          <div class="bottom">
            <div>
              <small>Card holder</small>
              <strong>{{ card().holder }}</strong>
            </div>
            <div>
              <small>Expires</small>
              <strong class="num">{{ card().expiry }}</strong>
            </div>
            <div class="network" [class]="card().network">
              @switch (card().network) {
                @case ('visa') { <span class="visa">VISA</span> }
                @case ('rupay') { <span class="rupay">RuPay<i>›</i></span> }
                @case ('mastercard') { <span class="mc"><i></i><i></i></span> }
              }
            </div>
          </div>
          @if (card().frozen) {
            <div class="frost"><nx-icon name="snowflake" [size]="26" /><span>Card frozen</span></div>
          }
        </div>
        <!-- Back -->
        <div class="face back" [class]="'theme-' + card().theme">
          <div class="mesh"></div>
          <div class="stripe"></div>
          <div class="sig">
            <div class="sig-strip"><em>{{ card().holder }}</em></div>
            <div class="cvv"><small>CVV</small><strong class="num">{{ revealed() ? (secret()?.cvv ?? card().cvv) : '•••' }}</strong></div>
          </div>
          <p class="fine">This card is property of NexaBank Ltd. If found, please return to any NexaBank branch or call 1800 000 0000. Use is subject to the cardholder agreement.</p>
        </div>
      </div>
    </div>
  `,
  styleUrl: './bank-card.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class BankCardVisual {
  protected readonly chipId = 'chipg' + ++chipSeq;
  readonly card = input.required<BankCard>();
  readonly revealed = input(false);
  /** The real number and CVV from POST /cards/{id}/reveal. Without it, the demo number is drawn. */
  readonly secret = input<CardSecrets | null>(null);
  readonly flipped = input(false);
  readonly tilt = input(true);

  protected readonly rx = signal(0);
  protected readonly ry = signal(0);
  protected readonly gx = signal(50);
  protected readonly gy = signal(0);

  protected readonly kindLabel = computed(() => ({ credit: 'Credit', debit: 'Debit', virtual: 'Virtual' })[this.card().kind]);

  /** Deterministic full card number for the demo, derived from last 4 digits. */
  protected readonly groups = computed(() => {
    const c = this.card();
    if (!this.revealed()) return ['••••', '••••', '••••', c.last4];
    const n = (this.secret()?.number ?? demoCardNumber(c)).replace(/\s/g, '');
    return [n.slice(0, 4), n.slice(4, 8), n.slice(8, 12), n.slice(12)];
  });

  onMove(e: PointerEvent): void {
    if (!this.tilt() || e.pointerType === 'touch') return;
    const r = (e.currentTarget as HTMLElement).getBoundingClientRect();
    const px = (e.clientX - r.left) / r.width;
    const py = (e.clientY - r.top) / r.height;
    this.ry.set((px - 0.5) * 14);
    this.rx.set((0.5 - py) * 12);
    this.gx.set(px * 100);
    this.gy.set(py * 100);
  }

  reset(): void {
    this.rx.set(0);
    this.ry.set(0);
    this.gx.set(50);
    this.gy.set(0);
  }
}
