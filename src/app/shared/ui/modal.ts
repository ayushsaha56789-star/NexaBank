import {
  ChangeDetectionStrategy,
  Component,
  DOCUMENT,
  DestroyRef,
  ElementRef,
  effect,
  inject,
  input,
  model,
} from '@angular/core';
import { Icon } from './icon';

/** How many modals are open, so the page stays locked until the last one closes. */
let openModals = 0;

/**
 * Accessible modal. Portals itself to <body>, locks scroll, closes on Esc /
 * backdrop, and becomes a bottom sheet on small screens. Modals can stack: the one opened
 * last is on top (e.g. the app-wide MPIN sheet over a screen's "Pay bill" sheet).
 *
 *   <nx-modal [(open)]="show" title="Pay bill" icon="receipt"> … <div modal-footer>…</div></nx-modal>
 */
@Component({
  selector: 'nx-modal',
  imports: [Icon],
  template: `
    @if (open()) {
      <div class="backdrop" animate.enter="anim-fade-in" animate.leave="anim-fade-out" (click)="dismiss()"></div>
      <div class="wrap" (keydown.escape)="dismiss()">
        <div
          class="dialog"
          [class]="'size-' + size()"
          role="dialog"
          aria-modal="true"
          [attr.aria-label]="title()"
          animate.enter="dialog-in"
          animate.leave="dialog-out"
          tabindex="-1"
        >
          @if (title() || icon()) {
            <header>
              @if (icon()) {
                <span class="icon-tile" [class.solid]="iconSolid()"><nx-icon [name]="icon()!" [size]="20" /></span>
              }
              <div class="grow">
                <h3 class="h3">{{ title() }}</h3>
                @if (subtitle()) {
                  <p class="sub">{{ subtitle() }}</p>
                }
              </div>
              @if (closable()) {
                <button class="icon-btn sm" (click)="dismiss()" aria-label="Close"><nx-icon name="x" [size]="18" /></button>
              }
            </header>
          }
          <div class="body"><ng-content /></div>
          <ng-content select="[modal-footer]" />
        </div>
      </div>
    }
  `,
  styles: `
    .backdrop {
      position: fixed;
      inset: 0;
      z-index: 900;
      background: var(--overlay);
      backdrop-filter: blur(6px);
      -webkit-backdrop-filter: blur(6px);
    }
    .wrap {
      position: fixed;
      inset: 0;
      z-index: 901;
      display: grid;
      place-items: center;
      padding: 24px;
      pointer-events: none;
      overflow-y: auto;
    }
    .dialog {
      pointer-events: auto;
      width: 100%;
      max-height: calc(100dvh - 48px);
      overflow-y: auto;
      background: var(--surface-raised);
      border: 1px solid var(--border);
      border-radius: var(--r-xl);
      box-shadow: var(--shadow-lg);
      outline: none;
    }
    .size-sm {
      max-width: 420px;
    }
    .size-md {
      max-width: 520px;
    }
    .size-lg {
      max-width: 720px;
    }
    header {
      display: flex;
      align-items: flex-start;
      gap: 14px;
      padding: 22px 22px 0;
    }
    .sub {
      color: var(--text-2);
      font-size: 13px;
      margin-top: 3px;
    }
    .body {
      padding: 20px 22px 22px;
    }
    :host ::ng-deep [modal-footer] {
      display: flex;
      gap: 10px;
      justify-content: flex-end;
      padding: 0 22px 22px;
    }
    .dialog-in {
      animation: scale-in 360ms var(--ease-out) both;
    }
    .dialog-out {
      animation: scale-out 180ms var(--ease) both;
    }
    @media (max-width: 640px) {
      .wrap {
        place-items: end stretch;
        padding: 0;
      }
      .dialog {
        max-width: none;
        border-radius: 26px 26px 0 0;
        max-height: 92dvh;
        padding-bottom: env(safe-area-inset-bottom);
      }
      .dialog::before {
        content: '';
        display: block;
        width: 40px;
        height: 4px;
        border-radius: 4px;
        background: var(--border-strong);
        margin: 10px auto 0;
      }
      .dialog-in {
        animation: slide-up 380ms var(--ease-out) both;
      }
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Modal {
  readonly open = model(false);
  readonly title = input<string>('');
  readonly subtitle = input<string>('');
  readonly icon = input<string | null>(null);
  readonly iconSolid = input(false);
  readonly size = input<'sm' | 'md' | 'lg'>('md');
  readonly closable = input(true);

  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
  private readonly doc = inject(DOCUMENT);
  private previousFocus: HTMLElement | null = null;
  private locked = false;

  constructor() {
    this.doc.body.appendChild(this.host);
    inject(DestroyRef).onDestroy(() => {
      this.unlock();
      this.host.remove();
    });

    effect(() => {
      if (this.open()) {
        this.previousFocus = this.doc.activeElement as HTMLElement;
        // Same z-index for every modal, so DOM order decides: move this one to the end.
        if (this.doc.body.lastElementChild !== this.host) this.doc.body.appendChild(this.host);
        this.lock();
        setTimeout(() => this.host.querySelector<HTMLElement>('.dialog')?.focus(), 30);
      } else {
        this.unlock();
        this.previousFocus?.focus?.();
      }
    });
  }

  private lock(): void {
    if (this.locked) return;
    this.locked = true;
    openModals++;
    this.doc.body.style.overflow = 'hidden';
  }

  private unlock(): void {
    if (!this.locked) return;
    this.locked = false;
    openModals = Math.max(0, openModals - 1);
    if (!openModals) this.doc.body.style.overflow = '';
  }

  dismiss(): void {
    if (this.closable()) this.open.set(false);
  }
}
