import { Location } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../../core/services/auth.service';
import { ThemeService } from '../../core/services/theme.service';
import { Icon } from '../../shared/ui/icon';
import { Logo } from '../../shared/ui/logo';

interface QuickLink {
  label: string;
  hint: string;
  url: string;
  icon: string;
}

/** Shown for any unknown URL. Offers the most likely destinations for a signed-in or signed-out visitor. */
@Component({
  selector: 'nx-not-found',
  imports: [RouterLink, Icon, Logo],
  template: `
    <header class="top">
      <a routerLink="/" aria-label="NexaBank home"><nx-logo [size]="30" /></a>
      <button type="button" class="btn btn-ghost btn-sm" (click)="theme.toggle()" [attr.aria-label]="theme.isDark() ? 'Switch to light mode' : 'Switch to dark mode'">
        <nx-icon [name]="theme.isDark() ? 'sun' : 'moon'" [size]="17" />
      </button>
    </header>

    <main class="wrap anim-fade-up">
      <div class="code" aria-hidden="true">4<span class="o"><nx-icon name="compass" [size]="56" /></span>4</div>
      <h1 class="h1">This page took a wrong turn</h1>
      <p class="muted lead">
        We couldn't find <code class="path">{{ path() }}</code>. It may have moved, or the link may be mistyped.
      </p>

      <div class="actions">
        @if (auth.isLoggedIn()) {
          <a class="btn btn-primary" routerLink="/app/dashboard"><nx-icon name="layout-dashboard" [size]="16" /> Go to dashboard</a>
        } @else {
          <a class="btn btn-primary" routerLink="/"><nx-icon name="house" [size]="16" /> Back to home</a>
        }
        @if (canGoBack) {
          <button type="button" class="btn btn-secondary" (click)="back()"><nx-icon name="arrow-left" [size]="16" /> Go back</button>
        }
      </div>

      <nav class="links" aria-label="Popular pages">
        <p class="eyebrow">Popular pages</p>
        <div class="grid">
          @for (l of links(); track l.url) {
            <a class="link" [routerLink]="l.url">
              <span class="icon-tile"><nx-icon [name]="l.icon" [size]="18" /></span>
              <span class="txt"><b>{{ l.label }}</b><small>{{ l.hint }}</small></span>
              <nx-icon class="chev" name="chevron-right" [size]="16" />
            </a>
          }
        </div>
      </nav>
    </main>
  `,
  styles: `
    :host {
      display: flex;
      flex-direction: column;
      min-height: 100dvh;
      background:
        radial-gradient(60% 50% at 50% 0%, var(--brand-tint-2), transparent 70%),
        var(--bg);
    }
    .top {
      display: flex;
      align-items: center;
      justify-content: space-between;
      padding: 18px clamp(16px, 4vw, 40px);
    }
    .wrap {
      flex: 1;
      display: flex;
      flex-direction: column;
      align-items: center;
      text-align: center;
      gap: 14px;
      width: min(640px, 100%);
      margin: 0 auto;
      padding: clamp(24px, 6vh, 64px) 20px 56px;
    }
    .code {
      display: flex;
      align-items: center;
      gap: 6px;
      font-family: var(--font-display);
      font-weight: 800;
      font-size: clamp(5rem, 16vw, 8.5rem);
      line-height: 1;
      letter-spacing: -0.04em;
      background: var(--grad-brand);
      -webkit-background-clip: text;
      background-clip: text;
      color: transparent;
    }
    .o {
      display: grid;
      place-items: center;
      width: 0.82em;
      height: 0.82em;
      border-radius: 50%;
      background: var(--grad-brand);
      color: #fff;
      box-shadow: var(--shadow-brand);
    }
    .lead {
      max-width: 46ch;
      overflow-wrap: anywhere;
    }
    .path {
      font-family: var(--font-mono, ui-monospace, monospace);
      font-size: 0.92em;
      padding: 1px 6px;
      border-radius: 6px;
      background: var(--surface-3);
      color: var(--text);
    }
    .actions {
      display: flex;
      flex-wrap: wrap;
      justify-content: center;
      gap: 10px;
      margin-top: 4px;
    }
    .links {
      width: 100%;
      margin-top: 28px;
      text-align: left;
    }
    .links .eyebrow {
      margin: 0 0 10px;
    }
    .grid {
      display: grid;
      grid-template-columns: repeat(2, minmax(0, 1fr));
      gap: 10px;
    }
    .link {
      display: flex;
      align-items: center;
      gap: 12px;
      padding: 12px 14px;
      border-radius: 14px;
      border: 1px solid var(--border);
      background: var(--surface);
      color: var(--text);
      text-decoration: none;
      box-shadow: var(--shadow-xs);
      transition: border-color 0.15s, transform 0.15s;
    }
    .link:hover {
      border-color: var(--brand);
      transform: translateY(-1px);
    }
    .link:focus-visible {
      outline: 2px solid var(--brand);
      outline-offset: 2px;
    }
    .txt {
      flex: 1;
      min-width: 0;
      display: grid;
    }
    .txt b {
      font-size: 14px;
      font-weight: 600;
    }
    .txt small {
      font-size: 12.5px;
      color: var(--text-3);
    }
    .chev {
      color: var(--text-3);
    }
    @media (max-width: 520px) {
      .grid {
        grid-template-columns: minmax(0, 1fr);
      }
    }
    @media (prefers-reduced-motion: reduce) {
      .link {
        transition: none;
      }
      .link:hover {
        transform: none;
      }
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class NotFoundPage {
  protected readonly auth = inject(AuthService);
  protected readonly theme = inject(ThemeService);
  private readonly location = inject(Location);
  private readonly router = inject(Router);

  /** Only offer "Go back" when there is somewhere in this tab to go back to. */
  protected readonly canGoBack = typeof history !== 'undefined' && history.length > 1;

  protected readonly path = computed(() => {
    const url = this.router.url.split(/[?#]/)[0] || '/';
    return url.length > 48 ? url.slice(0, 45) + '…' : url;
  });

  protected readonly links = computed<QuickLink[]>(() =>
    this.auth.isLoggedIn()
      ? [
          { label: 'Transfers', hint: 'Send money to any bank', url: '/app/transfers', icon: 'send' },
          { label: 'UPI', hint: 'Scan, pay and request', url: '/app/upi', icon: 'qr-code' },
          { label: 'Cards', hint: 'Freeze, limits and controls', url: '/app/cards', icon: 'credit-card' },
          { label: 'Help Center', hint: 'FAQs, guides and support', url: '/app/help', icon: 'life-buoy' },
        ]
      : [
          { label: 'Log in', hint: 'Or try the demo account', url: '/login', icon: 'log-in' },
          { label: 'Open an account', hint: 'Takes about 2 minutes', url: '/register', icon: 'user-plus' },
        ],
  );

  protected back(): void {
    this.location.back();
  }
}
