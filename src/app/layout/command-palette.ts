import { ChangeDetectionStrategy, Component, ElementRef, computed, effect, inject, signal, viewChild } from '@angular/core';
import { Router } from '@angular/router';
import { CATEGORIES } from '../core/data/categories';
import { HELP_ARTICLES } from '../core/data/help-articles';
import { BankStore } from '../core/services/bank.store';
import { I18nService, TranslatePipe } from '../core/services/i18n.service';
import { OnboardingService } from '../core/services/onboarding.service';
import { ThemeService } from '../core/services/theme.service';
import { formatINR } from '../shared/pipes/inr.pipe';
import { Icon } from '../shared/ui/icon';
import { LayoutService } from './layout.service';
import { ALL_NAV_ITEMS } from './nav';

interface PaletteItem {
  id: string;
  group: string;
  label: string;
  sub?: string;
  icon: string;
  tone?: string;
  trailing?: string;
  keywords?: string;
  run: () => void;
}

/** Ctrl/⌘ + K — jump to pages, run actions, find payees, transactions and help. */
@Component({
  selector: 'nx-command-palette',
  imports: [Icon, TranslatePipe],
  templateUrl: './command-palette.html',
  styleUrl: './command-palette.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CommandPalette {
  protected readonly layout = inject(LayoutService);
  private readonly router = inject(Router);
  private readonly store = inject(BankStore);
  private readonly theme = inject(ThemeService);
  private readonly i18n = inject(I18nService);
  private readonly onboarding = inject(OnboardingService);

  private readonly input = viewChild<ElementRef<HTMLInputElement>>('q');
  private readonly listEl = viewChild<ElementRef<HTMLElement>>('list');
  protected readonly query = signal('');
  protected readonly active = signal(0);

  constructor() {
    effect(() => {
      if (this.layout.paletteOpen()) {
        this.query.set('');
        this.active.set(0);
        queueMicrotask(() => this.input()?.nativeElement.focus());
      }
    });
  }

  private go(url: string, extras?: Record<string, string>): void {
    this.close();
    this.router.navigate([url], { queryParams: extras });
  }

  private readonly actions = computed<PaletteItem[]>(() => [
    { id: 'a-send', group: 'Quick actions', label: this.i18n.t('action.send'), sub: 'Bank transfer to any account', icon: 'send', keywords: 'transfer neft imps pay', run: () => this.go('/app/transfers') },
    { id: 'a-upi', group: 'Quick actions', label: this.i18n.t('action.upi'), sub: 'Pay any UPI ID or contact', icon: 'at-sign', keywords: 'upi vpa pay', run: () => this.go('/app/upi') },
    { id: 'a-scan', group: 'Quick actions', label: this.i18n.t('action.scan'), sub: 'Scan & pay at any store', icon: 'scan-line', keywords: 'qr scan merchant', run: () => this.go('/app/upi', { scan: '1' }) },
    { id: 'a-bills', group: 'Quick actions', label: this.i18n.t('action.bills'), sub: `${this.store.dueBills().length} bills due soon`, icon: 'receipt', keywords: 'electricity mobile recharge broadband', run: () => this.go('/app/bills') },
    { id: 'a-add', group: 'Quick actions', label: this.i18n.t('action.addMoney'), sub: 'Top up from another bank', icon: 'plus', keywords: 'deposit topup load', run: () => this.go('/app/accounts', { add: '1' }) },
    { id: 'a-fd', group: 'Quick actions', label: 'Open a fixed deposit', sub: 'Up to 7.4% p.a.', icon: 'vault', keywords: 'fd invest deposit', run: () => this.go('/app/savings', { fd: '1' }) },
    { id: 'a-freeze', group: 'Quick actions', label: 'Freeze a card', sub: 'Instantly block card payments', icon: 'snowflake', keywords: 'lost stolen block card', run: () => this.go('/app/cards', { freeze: '1' }) },
    { id: 'a-ai', group: 'Quick actions', label: 'Ask Nexa AI', sub: 'Questions about your money', icon: 'sparkles', keywords: 'assistant chat ai help', run: () => this.go('/app/assistant') },
    {
      id: 'a-theme', group: 'Preferences', label: this.theme.isDark() ? 'Switch to light mode' : 'Switch to dark mode', icon: this.theme.isDark() ? 'sun' : 'moon', keywords: 'theme dark light appearance',
      run: () => { this.close(); this.theme.toggle(); },
    },
    {
      id: 'a-privacy', group: 'Preferences', label: this.store.privacy() ? 'Show balances' : 'Hide balances', icon: this.store.privacy() ? 'eye' : 'eye-off', keywords: 'privacy blur mask',
      run: () => { this.store.privacy.update((p) => !p); this.close(); },
    },
    {
      id: 'a-lang', group: 'Preferences', label: this.i18n.lang() === 'en' ? 'Switch to Hindi · हिन्दी' : 'Switch to English', icon: 'languages', keywords: 'language hindi english',
      run: () => { this.i18n.lang.update((l) => (l === 'en' ? 'hi' : 'en')); this.close(); },
    },
    { id: 'a-tour', group: 'Preferences', label: this.i18n.t('common.tour'), icon: 'compass', keywords: 'onboarding guide walkthrough', run: () => { this.close(); this.onboarding.startTour(); } },
  ]);

  private readonly pages = computed<PaletteItem[]>(() =>
    ALL_NAV_ITEMS.map((n) => ({ id: 'p-' + n.link, group: 'Pages', label: this.i18n.t(n.label), icon: n.icon, trailing: 'Page', keywords: n.link, run: () => this.go(n.link) })),
  );

  protected readonly results = computed<PaletteItem[]>(() => {
    const q = this.query().trim().toLowerCase();
    if (!q) {
      return [...this.actions().slice(0, 6), ...this.pages().slice(0, 6)];
    }
    const hit = (...s: (string | undefined)[]) => s.some((x) => x?.toLowerCase().includes(q));
    const pages = this.pages().filter((p) => hit(p.label, p.keywords));
    const actions = this.actions().filter((a) => hit(a.label, a.sub, a.keywords));
    const payees = this.store
      .payees()
      .filter((p) => hit(p.name, p.nickname, p.bank, p.upiId))
      .slice(0, 4)
      .map<PaletteItem>((p) => ({ id: 'y-' + p.id, group: 'People', label: `Send money to ${p.name}`, sub: `${p.bank} · ${p.upiId ?? '••' + p.accountNumber.slice(-4)}`, icon: 'user-round', run: () => this.go('/app/transfers', { payee: p.id }) }));
    const txns = this.store
      .transactions()
      .filter((t) => hit(t.title, t.subtitle, CATEGORIES[t.category]?.label, t.reference))
      .slice(0, 5)
      .map<PaletteItem>((t) => ({
        id: 't-' + t.id,
        group: 'Transactions',
        label: t.title,
        sub: `${new Date(t.date).toLocaleDateString('en-IN', { day: 'numeric', month: 'short' })} · ${CATEGORIES[t.category]?.label ?? t.category} · ${t.mode}`,
        icon: CATEGORIES[t.category]?.icon ?? 'receipt',
        tone: t.type === 'credit' ? 'pos' : undefined,
        trailing: this.store.privacy() ? '₹ ••••' : (t.type === 'credit' ? '+' : '−') + formatINR(t.amount),
        run: () => this.go('/app/accounts', { txn: t.id }),
      }));
    const help = HELP_ARTICLES.filter((a) => hit(a.q, ...a.tags))
      .slice(0, 4)
      .map<PaletteItem>((a) => ({ id: 'h-' + a.id, group: 'Help articles', label: a.q, icon: 'circle-help', tone: 'info', run: () => this.go('/app/help', { article: a.id }) }));
    return [...pages, ...actions, ...payees, ...txns, ...help];
  });

  protected readonly groups = computed(() => {
    const out: { name: string; items: { item: PaletteItem; index: number }[] }[] = [];
    this.results().forEach((item, index) => {
      let g = out.find((x) => x.name === item.group);
      if (!g) out.push((g = { name: item.group, items: [] }));
      g.items.push({ item, index });
    });
    return out;
  });

  protected onInput(v: string): void {
    this.query.set(v);
    this.active.set(0);
  }

  protected onKey(e: KeyboardEvent): void {
    const n = this.results().length;
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      if (!n) return;
      this.active.update((i) => (i + (e.key === 'ArrowDown' ? 1 : -1) + n) % n);
      queueMicrotask(() => this.listEl()?.nativeElement.querySelector('.active')?.scrollIntoView({ block: 'nearest' }));
    } else if (e.key === 'Enter') {
      e.preventDefault();
      this.results()[this.active()]?.run();
    } else if (e.key === 'Escape') {
      this.close();
    }
  }

  protected close(): void {
    this.layout.paletteOpen.set(false);
  }
}
