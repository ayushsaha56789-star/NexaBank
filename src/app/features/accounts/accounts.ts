import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, inject, signal, untracked } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { CATEGORIES } from '../../core/data/categories';
import { IFSC_BANKS } from '../../core/data/mock-data';
import { Account, AccountType, CategoryId, Transaction, TxnMode } from '../../core/models/banking.models';
import { BankStore } from '../../core/services/bank.store';
import { ToastService } from '../../core/services/toast.service';
import { ProgressRing } from '../../shared/charts/progress-ring';
import { Sparkline } from '../../shared/charts/sparkline';
import { TooltipDirective } from '../../shared/directives/tooltip.directive';
import { MaskPipe } from '../../shared/pipes/inr.pipe';
import { Icon } from '../../shared/ui/icon';
import { Modal } from '../../shared/ui/modal';
import { Money } from '../../shared/ui/money';
import { SuccessReceipt } from '../../shared/ui/success-receipt';
import { TxnDetail } from '../../shared/ui/txn-detail';
import { copyText, downloadCsv, downloadReceipt } from '../../shared/utils/files';

const TYPE_LABEL: Record<AccountType, string> = {
  savings: 'Savings account',
  salary: 'Salary account',
  current: 'Current account',
  'fixed-deposit': 'Fixed deposit',
};

const TYPE_GRAD: Record<AccountType, string> = {
  savings: 'var(--grad-brand)',
  salary: 'var(--grad-ocean)',
  current: 'var(--grad-sunset)',
  'fixed-deposit': 'var(--grad-gold)',
};

type Flow = 'all' | 'in' | 'out';
type Range = '7' | '30' | '90' | 'all';
type StatementPeriod = 'this' | 'last' | '3m' | '6m';

const DAY = 86_400_000;
const PAGE = 30;

const ADD_SOURCES = ['Linked debit card ••8842', 'UPI from another bank', 'Net banking transfer'];

@Component({
  selector: 'nx-accounts',
  imports: [RouterLink, DatePipe, Icon, Money, Modal, TxnDetail, SuccessReceipt, ProgressRing, Sparkline, TooltipDirective, MaskPipe],
  templateUrl: './accounts.html',
  styleUrl: './accounts.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class AccountsPage {
  protected readonly store = inject(BankStore);
  private readonly toast = inject(ToastService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  protected readonly categories = CATEGORIES;
  protected readonly categoryList = Object.values(CATEGORIES);
  protected readonly modes: TxnMode[] = ['UPI', 'IMPS', 'NEFT', 'RTGS', 'Card', 'Auto-debit', 'ATM'];
  protected readonly typeLabel = TYPE_LABEL;
  protected readonly typeGrad = TYPE_GRAD;
  protected readonly sources = ADD_SOURCES;

  // ── Selected account ──
  protected readonly selectedId = signal<string | null>(null);
  protected readonly account = computed<Account | undefined>(() => {
    const id = this.selectedId();
    return (id && this.store.accountById(id)) || this.store.primaryAccount();
  });
  protected readonly isFd = computed(() => this.account()?.type === 'fixed-deposit');
  protected readonly showNumber = signal(false);

  protected readonly bankName = computed(() => IFSC_BANKS[this.account()?.ifsc.slice(0, 4) ?? ''] ?? 'NexaBank');
  protected readonly ifscTip = computed(() => {
    const a = this.account();
    return a ? `IFSC identifies your branch for NEFT, RTGS and IMPS: ${this.bankName()}, ${a.branch}` : '';
  });

  protected readonly accountTxns = computed(() => {
    const id = this.account()?.id;
    return this.store.transactions().filter((t) => t.accountId === id);
  });

  /** Balance over the last 30 days, reconstructed from balanceAfter. */
  protected readonly trend = computed(() => {
    const a = this.account();
    if (!a) return [];
    const txns = this.accountTxns();
    const now = Date.now();
    const out: number[] = [];
    for (let d = 29; d >= 0; d--) {
      const end = now - d * DAY;
      const last = txns.find((t) => new Date(t.date).getTime() <= end && t.balanceAfter != null);
      out.push(last?.balanceAfter ?? (out.length ? out[out.length - 1] : a.balance));
    }
    out[out.length - 1] = a.balance;
    return out;
  });

  protected readonly monthFlow = computed(() => {
    const start = new Date();
    start.setDate(1);
    start.setHours(0, 0, 0, 0);
    let income = 0;
    let spend = 0;
    for (const t of this.accountTxns()) {
      if (new Date(t.date) < start || t.status === 'failed') continue;
      if (t.type === 'credit') income += t.amount;
      else spend += t.amount;
    }
    return { income, spend };
  });

  protected readonly fd = computed(() => {
    const a = this.account();
    if (!a || a.type !== 'fixed-deposit' || !a.maturityDate) return null;
    const start = new Date(a.openedOn).getTime();
    const end = new Date(a.maturityDate).getTime();
    const now = Date.now();
    const progress = Math.min(1, Math.max(0, (now - start) / (end - start)));
    const maturity = a.maturityAmount ?? a.balance;
    const earned = (maturity - a.balance) * progress;
    const daysLeft = Math.max(0, Math.ceil((end - now) / DAY));
    const tenureDays = Math.round((end - start) / DAY);
    return { progress, maturity, earned, daysLeft, tenureDays, interest: maturity - a.balance };
  });

  // ── Transaction filters ──
  protected readonly query = signal('');
  protected readonly flow = signal<Flow>('all');
  protected readonly category = signal<CategoryId | ''>('');
  protected readonly mode = signal<TxnMode | ''>('');
  protected readonly range = signal<Range>('90');
  protected readonly limit = signal(PAGE);
  protected readonly filtersOpen = signal(false);

  protected readonly activeFilters = computed(
    () => (this.category() ? 1 : 0) + (this.mode() ? 1 : 0) + (this.flow() !== 'all' ? 1 : 0) + (this.range() !== '90' ? 1 : 0),
  );

  protected readonly filtered = computed(() => {
    const q = this.query().trim().toLowerCase();
    const flow = this.flow();
    const cat = this.category();
    const mode = this.mode();
    const range = this.range();
    const since = range === 'all' ? 0 : Date.now() - Number(range) * DAY;
    return this.accountTxns().filter(
      (t) =>
        (flow === 'all' || (flow === 'in' ? t.type === 'credit' : t.type === 'debit')) &&
        (!cat || t.category === cat) &&
        (!mode || t.mode === mode) &&
        new Date(t.date).getTime() >= since &&
        (!q ||
          t.title.toLowerCase().includes(q) ||
          t.subtitle.toLowerCase().includes(q) ||
          t.reference.toLowerCase().includes(q) ||
          String(t.amount).includes(q)),
    );
  });

  protected readonly filteredTotals = computed(() => {
    let inn = 0;
    let out = 0;
    for (const t of this.filtered()) {
      if (t.status === 'failed') continue;
      if (t.type === 'credit') inn += t.amount;
      else out += t.amount;
    }
    return { inn, out };
  });

  /** Visible transactions grouped under day headings. */
  protected readonly groups = computed(() => {
    const groups: { day: string; label: string; items: Transaction[] }[] = [];
    const today = new Date().toDateString();
    const yesterday = new Date(Date.now() - DAY).toDateString();
    for (const t of this.filtered().slice(0, this.limit())) {
      const d = new Date(t.date);
      const key = d.toDateString();
      let g = groups[groups.length - 1];
      if (!g || g.day !== key) {
        const label =
          key === today
            ? 'Today'
            : key === yesterday
              ? 'Yesterday'
              : d.toLocaleDateString('en-IN', { weekday: 'short', day: 'numeric', month: 'short', year: d.getFullYear() === new Date().getFullYear() ? undefined : 'numeric' });
        g = { day: key, label, items: [] };
        groups.push(g);
      }
      g.items.push(t);
    }
    return groups;
  });

  // ── Detail ──
  protected readonly detailOpen = signal(false);
  protected readonly selectedTxn = signal<Transaction | null>(null);

  // ── Statement ──
  protected readonly statementOpen = signal(false);
  protected readonly statementPeriod = signal<StatementPeriod>('this');
  protected readonly statementPeriods: { id: StatementPeriod; label: string }[] = [
    { id: 'this', label: 'This month' },
    { id: 'last', label: 'Last month' },
    { id: '3m', label: 'Last 3 months' },
    { id: '6m', label: 'Last 6 months' },
  ];
  protected readonly statementRange = computed(() => {
    const now = new Date();
    const p = this.statementPeriod();
    const from = new Date(now.getFullYear(), now.getMonth() - (p === 'this' ? 0 : p === 'last' ? 1 : p === '3m' ? 2 : 5), 1);
    const to = p === 'last' ? new Date(now.getFullYear(), now.getMonth(), 0, 23, 59, 59) : now;
    return { from, to };
  });
  protected readonly statementRows = computed(() => {
    const { from, to } = this.statementRange();
    return this.accountTxns().filter((t) => {
      const d = new Date(t.date);
      return d >= from && d <= to;
    });
  });

  // ── Add money ──
  protected readonly addOpen = signal(false);
  protected readonly addAmount = signal<number | null>(null);
  protected readonly addTo = signal<string>('');
  protected readonly addSource = signal(ADD_SOURCES[0]);
  protected readonly addBusy = signal(false);
  protected readonly addError = signal('');
  protected readonly addDone = signal<Transaction | null>(null);
  protected readonly quickAmounts = [1000, 5000, 10000, 25000];

  constructor() {
    // Deep links: ?account=<id>, ?txn=<id>, ?add=1, ?q=<search>, ?category=<id>
    effect(() => {
      const ready = this.store.ready();
      const params = this.route.snapshot.queryParamMap;
      if (!ready) return;
      untracked(() => {
        const acc = params.get('account');
        if (acc && this.store.accountById(acc)) this.selectedId.set(acc);
        const txnId = params.get('txn');
        if (txnId) {
          const t = this.store.transactions().find((x) => x.id === txnId);
          if (t) {
            if (!acc) this.selectedId.set(t.accountId);
            this.openTxn(t);
          }
        }
        if (params.get('add')) this.openAdd();
        const q = params.get('q');
        const cat = params.get('category');
        if (q) this.query.set(q.slice(0, 60));
        if (cat && cat in CATEGORIES) {
          this.category.set(cat as CategoryId);
          this.filtersOpen.set(true);
        }
        if (q || (cat && cat in CATEGORIES)) this.range.set('all');
        if (acc || txnId || params.get('add') || q || cat) {
          this.router.navigate([], { relativeTo: this.route, queryParams: {}, replaceUrl: true });
        }
      });
    });
  }

  protected select(a: Account): void {
    this.selectedId.set(a.id);
    this.showNumber.set(false);
    this.limit.set(PAGE);
  }

  protected openTxn(t: Transaction): void {
    this.selectedTxn.set(t);
    this.detailOpen.set(true);
  }

  protected async copy(value: string, what: string): Promise<void> {
    const ok = await copyText(value);
    if (ok) this.toast.success(`${what} copied`, value);
    else this.toast.error('Could not copy', 'Your browser blocked clipboard access.');
  }

  protected shareDetails(): void {
    const a = this.account();
    if (!a) return;
    const text = `${this.store.fullName()}\n${a.name}\nA/c no: ${a.number}\nIFSC: ${a.ifsc}\n${this.bankName()}, ${a.branch}`;
    void this.copy(text, 'Account details');
  }

  protected resetFilters(): void {
    this.query.set('');
    this.flow.set('all');
    this.category.set('');
    this.mode.set('');
    this.range.set('90');
    this.limit.set(PAGE);
  }

  protected setQuery(e: Event): void {
    this.query.set((e.target as HTMLInputElement).value);
    this.limit.set(PAGE);
  }

  protected downloadStatement(): void {
    const a = this.account();
    if (!a) return;
    const rows = this.statementRows();
    const { from, to } = this.statementRange();
    const fmt = (d: Date) => d.toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' });
    const iso = (d: Date) => d.toISOString().slice(0, 10);
    downloadCsv(
      `NexaBank-statement-${a.number.slice(-4)}-${iso(from)}-to-${iso(to)}.csv`,
      ['Date', 'Description', 'Details', 'Category', 'Mode', 'Reference', 'Debit (INR)', 'Credit (INR)', 'Balance (INR)', 'Status'],
      rows
        .slice()
        .reverse()
        .map((t) => [
          new Date(t.date).toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' }),
          t.title,
          t.subtitle,
          CATEGORIES[t.category]?.label ?? t.category,
          t.mode,
          t.reference,
          t.type === 'debit' ? t.amount.toFixed(2) : '',
          t.type === 'credit' ? t.amount.toFixed(2) : '',
          t.balanceAfter != null ? t.balanceAfter.toFixed(2) : '',
          t.status,
        ]),
    );
    this.statementOpen.set(false);
    this.toast.success('Statement downloaded', `${rows.length} transactions · ${fmt(from)} – ${fmt(to)}`);
  }

  // ── Add money ──
  protected openAdd(): void {
    const a = this.account();
    this.addTo.set(a && a.type !== 'fixed-deposit' ? a.id : (this.store.primaryAccount()?.id ?? ''));
    this.addAmount.set(null);
    this.addError.set('');
    this.addDone.set(null);
    this.addOpen.set(true);
  }

  protected setAddAmount(e: Event): void {
    const v = (e.target as HTMLInputElement).value.replace(/[^\d.]/g, '');
    this.addAmount.set(v ? Number(v) : null);
    this.addError.set('');
  }

  protected async submitAdd(): Promise<void> {
    const amount = this.addAmount() ?? 0;
    if (amount <= 0) return this.addError.set('Enter an amount greater than zero.');
    if (amount > 200000) return this.addError.set('You can add up to ₹2,00,000 at a time.');
    this.addBusy.set(true);
    this.addError.set('');
    try {
      const t = await this.store.addMoney(this.addTo(), amount, this.addSource());
      this.addDone.set(t);
    } catch (e) {
      this.addError.set(e instanceof Error ? e.message : 'Something went wrong. Please try again.');
    } finally {
      this.addBusy.set(false);
    }
  }

  protected addReceipt(t: Transaction): void {
    const a = this.store.accountById(t.accountId);
    downloadReceipt({
      title: 'Money added',
      amount: t.amount,
      direction: 'credit',
      status: t.status,
      reference: t.reference,
      date: t.date,
      rows: [
        { label: 'Source', value: this.addSource() },
        ...(a ? [{ label: 'Credited to', value: `${a.name} ••••${a.number.slice(-4)}` }] : []),
      ],
    });
    this.toast.success('Receipt downloaded', 'Open it and press Ctrl + P to save as PDF.');
  }

  protected accountLabel(id: string): string {
    const a = this.store.accountById(id);
    return a ? `${a.name} ••••${a.number.slice(-4)}` : '';
  }

  protected icon(t: Transaction): string {
    return CATEGORIES[t.category]?.icon ?? 'wallet';
  }
}
