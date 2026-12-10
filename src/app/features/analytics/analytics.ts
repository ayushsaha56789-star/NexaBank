import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, inject, signal, untracked } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { CATEGORIES } from '../../core/data/categories';
import { CategoryId, Transaction } from '../../core/models/banking.models';
import { BankStore } from '../../core/services/bank.store';
import { isIncome, isSpend, monthlySummary, pctChange } from '../../core/services/insights';
import { ToastService } from '../../core/services/toast.service';
import { BarChart } from '../../shared/charts/bar-chart';
import { categoryColor, categorySlices } from '../../shared/charts/category-colors';
import { ChartSeries } from '../../shared/charts/chart-utils';
import { DonutChart } from '../../shared/charts/donut-chart';
import { formatINR } from '../../shared/pipes/inr.pipe';
import { downloadCsv } from '../../shared/utils/files';
import { Icon } from '../../shared/ui/icon';
import { Modal } from '../../shared/ui/modal';
import { Money } from '../../shared/ui/money';
import { TxnDetail } from '../../shared/ui/txn-detail';
import { PaceChart } from './pace-chart';

type Period = 'this' | 'last' | '3m' | '6m';

interface Range {
  from: Date;
  to: Date;
  /** Same-length window just before, for "vs" numbers. Null when the data does not cover it. */
  prev: { from: Date; to: Date } | null;
  /** Months covered (fractional for the running month), for monthly averages. */
  months: number;
}

interface CatRow {
  category: CategoryId;
  label: string;
  icon: string;
  color: string;
  total: number;
  count: number;
  share: number;
  change: number | null;
}

interface MerchantRow {
  title: string;
  category: CategoryId;
  total: number;
  count: number;
}

interface BudgetRow {
  category: CategoryId;
  label: string;
  icon: string;
  budget: number;
  spent: number;
  pct: number;
  status: 'ok' | 'near' | 'over';
}

interface Insight {
  id: string;
  icon: string;
  tone: 'pos' | 'neg' | 'warn' | 'info';
  title: string;
  text: string;
  action?: { label: string; icon: string; run: () => void };
}

interface Bucket {
  label: string;
  from: Date;
  to: Date;
}

const PERIODS: { id: Period; label: string; short: string }[] = [
  { id: 'this', label: 'This month', short: 'This month' },
  { id: 'last', label: 'Last month', short: 'Last month' },
  { id: '3m', label: 'Last 3 months', short: '3M' },
  { id: '6m', label: 'Last 6 months', short: '6M' },
];

/** Categories a person can budget for (money that leaves for spending). */
const BUDGETABLE: CategoryId[] = ['food', 'groceries', 'shopping', 'travel', 'bills', 'entertainment', 'rent', 'health', 'fuel'];

const DAY = 86_400_000;
/** Rent and transfers go to people, not merchants, so the merchant list leaves them out unless focused. */
const NOT_MERCHANTS: CategoryId[] = ['rent', 'transfers'];
const endOfDay = (d: Date) => new Date(d.getFullYear(), d.getMonth(), d.getDate(), 23, 59, 59, 999);
const monthStart = (now: Date, offset: number) => new Date(now.getFullYear(), now.getMonth() + offset, 1);
const monthEnd = (now: Date, offset: number) => new Date(now.getFullYear(), now.getMonth() + offset + 1, 0, 23, 59, 59, 999);
const daysIn = (d: Date) => new Date(d.getFullYear(), d.getMonth() + 1, 0).getDate();
const monthName = (d: Date, style: 'long' | 'short' = 'long') => d.toLocaleString('en-IN', { month: style });
const roundTo = (v: number, step: number) => Math.max(step, Math.round(v / step) * step);

@Component({
  selector: 'nx-analytics',
  imports: [BarChart, DonutChart, PaceChart, Icon, Money, Modal, TxnDetail, DatePipe],
  templateUrl: './analytics.html',
  styleUrl: './analytics.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class AnalyticsPage {
  protected readonly store = inject(BankStore);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly periods = PERIODS;
  protected readonly categories = CATEGORIES;
  protected readonly now = new Date();

  protected readonly period = signal<Period>('this');
  /** Category the page is focused on (from the legend or ?category=). */
  protected readonly focus = signal<CategoryId | null>(null);
  /** Legend row under the pointer, mirrored onto the donut. */
  protected readonly hoverCat = signal<CategoryId | 'other' | null>(null);
  protected readonly flowTable = signal(false);

  // ── Period window ──
  protected readonly range = computed<Range>(() => {
    const now = this.now;
    const p = this.period();
    const dayFrac = now.getDate() / daysIn(now);
    if (p === 'this') {
      const prevEnd = endOfDay(new Date(now.getFullYear(), now.getMonth() - 1, Math.min(now.getDate(), daysIn(monthStart(now, -1)))));
      return { from: monthStart(now, 0), to: now, prev: { from: monthStart(now, -1), to: prevEnd }, months: dayFrac };
    }
    if (p === 'last') return { from: monthStart(now, -1), to: monthEnd(now, -1), prev: { from: monthStart(now, -2), to: monthEnd(now, -2) }, months: 1 };
    const n = p === '3m' ? 3 : 6;
    // The data holds six months, so only the 3-month view has a full window to compare against.
    const prev = n === 3 ? { from: monthStart(now, -5), to: new Date(monthStart(now, -2).getTime() - 1) } : null;
    return { from: monthStart(now, -(n - 1)), to: now, prev, months: n - 1 + dayFrac };
  });
  protected readonly periodLabel = computed(() => {
    const r = this.range();
    const p = this.period();
    if (p === 'this') return `${monthName(r.from)} so far`;
    if (p === 'last') return `${monthName(r.from)} ${r.from.getFullYear()}`;
    return `${monthName(r.from, 'short')} – ${monthName(r.to, 'short')} ${r.to.getFullYear()}`;
  });
  protected readonly prevLabel = computed(() => {
    const p = this.period();
    const r = this.range();
    if (!r.prev) return '';
    if (p === 'this') return `same days of ${monthName(r.prev.from)}`;
    if (p === 'last') return monthName(r.prev.from);
    return 'previous 3 months';
  });

  private readonly inRange = (t: Transaction, from: Date, to: Date) => {
    const d = new Date(t.date);
    return d >= from && d <= to;
  };
  protected readonly txns = computed(() => {
    const { from, to } = this.range();
    return this.store.transactions().filter((t) => this.inRange(t, from, to));
  });
  private readonly prevTxns = computed(() => {
    const prev = this.range().prev;
    return prev ? this.store.transactions().filter((t) => this.inRange(t, prev.from, prev.to)) : [];
  });

  // ── KPIs ──
  private totals(list: Transaction[]) {
    let spent = 0;
    let earned = 0;
    let invested = 0;
    for (const t of list) {
      if (isSpend(t)) spent += t.amount;
      else if (isIncome(t)) earned += t.amount;
      else if (t.type === 'debit' && t.status === 'success' && t.category === 'investments') invested += t.amount;
    }
    const rate = earned > 0 ? ((earned - spent) / earned) * 100 : 0;
    return { spent, earned, invested, rate };
  }
  protected readonly kpi = computed(() => this.totals(this.txns()));
  protected readonly kpiPrev = computed(() => (this.range().prev ? this.totals(this.prevTxns()) : null));
  protected readonly kpiTiles = computed(() => {
    const k = this.kpi();
    const p = this.kpiPrev();
    const months = this.range().months;
    const avg = (v: number) => (this.period() === '3m' || this.period() === '6m' ? `${formatINR(v / Math.max(1, months), { decimals: false, compact: true })} a month on average` : '');
    return [
      { id: 'spent', label: 'Spent', icon: 'arrow-up-right', tone: 'neg', value: k.spent, change: p ? pctChange(k.spent, p.spent) : null, goodWhenUp: false, foot: avg(k.spent), pts: false },
      { id: 'earned', label: 'Earned', icon: 'arrow-down-left', tone: 'pos', value: k.earned, change: p ? pctChange(k.earned, p.earned) : null, goodWhenUp: true, foot: avg(k.earned), pts: false },
      { id: 'invested', label: 'Invested', icon: 'trending-up', tone: 'info', value: k.invested, change: p ? pctChange(k.invested, p.invested) : null, goodWhenUp: true, foot: 'SIPs and investments', pts: false },
      { id: 'rate', label: 'Savings rate', icon: 'piggy-bank', tone: 'brand', value: k.rate, change: p ? k.rate - p.rate : null, goodWhenUp: true, foot: 'Of income not spent', pts: true },
    ] as const;
  });

  // ── Income vs spending ──
  private readonly buckets = computed<Bucket[]>(() => {
    const r = this.range();
    const p = this.period();
    if (p === 'this' || p === 'last') {
      const m = r.from;
      const last = daysIn(m);
      const mon = monthName(m, 'short');
      const out: Bucket[] = [];
      for (let d = 1; d <= last; d += 7) {
        const from = new Date(m.getFullYear(), m.getMonth(), d);
        if (from > r.to) break;
        const endDay = d + 6 >= last - 2 ? last : d + 6;
        out.push({ label: `${d}–${endDay} ${mon}`, from, to: endOfDay(new Date(m.getFullYear(), m.getMonth(), endDay)) });
        if (endDay === last) break;
      }
      return out;
    }
    const n = p === '3m' ? 3 : 6;
    return Array.from({ length: n }, (_, i) => {
      const off = -(n - 1) + i;
      return { label: monthName(monthStart(this.now, off), 'short'), from: monthStart(this.now, off), to: monthEnd(this.now, off) };
    });
  });
  protected readonly flowRows = computed(() =>
    this.buckets().map((b) => {
      const list = this.txns().filter((t) => this.inRange(t, b.from, b.to));
      const t = this.totals(list);
      return { label: b.label, income: Math.round(t.earned), spent: Math.round(t.spent), net: Math.round(t.earned - t.spent) };
    }),
  );
  protected readonly flowLabels = computed(() => this.flowRows().map((r) => r.label));
  protected readonly flowSeries = computed<ChartSeries[]>(() => [
    { name: 'Income', color: 'var(--series-1)', values: this.flowRows().map((r) => r.income) },
    { name: 'Spending', color: 'var(--series-2)', values: this.flowRows().map((r) => r.spent) },
  ]);

  // ── Categories ──
  private catTotals(list: Transaction[]) {
    const map = new Map<CategoryId, { total: number; count: number }>();
    for (const t of list) {
      if (!isSpend(t)) continue;
      const c = map.get(t.category) ?? { total: 0, count: 0 };
      c.total += t.amount;
      c.count++;
      map.set(t.category, c);
    }
    return map;
  }
  protected readonly catRows = computed<CatRow[]>(() => {
    const now = this.catTotals(this.txns());
    const before = this.range().prev ? this.catTotals(this.prevTxns()) : null;
    const spent = this.kpi().spent || 1;
    return [...now.entries()]
      .map(([category, v]) => ({
        category,
        label: CATEGORIES[category]?.label ?? category,
        icon: CATEGORIES[category]?.icon ?? 'wallet',
        color: categoryColor(category),
        total: v.total,
        count: v.count,
        share: (v.total / spent) * 100,
        change: before ? (before.get(category)?.total ? pctChange(v.total, before.get(category)!.total) : null) : null,
      }))
      .sort((a, b) => b.total - a.total);
  });
  protected readonly slices = computed(() =>
    categorySlices(
      this.catRows().map((r) => ({ category: r.category, total: r.total })),
      (c) => CATEGORIES[c]?.label ?? c,
    ),
  );
  /** Donut slice index for a category: its own slice, or the folded "Other" slice. */
  private sliceIndex(c: CategoryId | 'other' | null): number {
    if (!c) return -1;
    const slices = this.slices();
    const own = slices.findIndex((s) => s.category === c);
    return own >= 0 ? own : slices.findIndex((s) => s.category === 'other');
  }
  protected readonly donutActive = computed(() => this.sliceIndex(this.hoverCat() ?? this.focus()));
  protected onDonutActive(i: number): void {
    this.hoverCat.set(i >= 0 ? (this.slices()[i]?.category ?? null) : null);
  }
  /** Legend rows dimmed while a donut slice or row is hovered. */
  protected isLit(row: CatRow): boolean {
    const h = this.hoverCat() ?? this.focus();
    if (!h) return true;
    if (h === row.category) return true;
    return h === 'other' && row.color === 'var(--series-other)';
  }
  protected readonly focusRow = computed(() => {
    const f = this.focus();
    return f ? (this.catRows().find((r) => r.category === f) ?? null) : null;
  });
  protected toggleFocus(c: CategoryId): void {
    this.focus.update((f) => (f === c ? null : c));
  }

  // ── Spending pace (always this month vs last) ──
  private cumulative(year: number, month: number, upTo: number, cat: CategoryId | null): number[] {
    const daily = new Array(upTo).fill(0);
    for (const t of this.store.transactions()) {
      if (!isSpend(t) || (cat && t.category !== cat)) continue;
      const d = new Date(t.date);
      if (d.getFullYear() !== year || d.getMonth() !== month || d.getDate() > upTo) continue;
      daily[d.getDate() - 1] += t.amount;
    }
    let run = 0;
    return daily.map((v) => Math.round((run += v)));
  }
  protected readonly pace = computed(() => {
    const now = this.now;
    const cat = this.focus();
    const prevMonth = monthStart(now, -1);
    const current = this.cumulative(now.getFullYear(), now.getMonth(), now.getDate(), cat);
    const previous = this.cumulative(prevMonth.getFullYear(), prevMonth.getMonth(), daysIn(prevMonth), cat);
    const day = now.getDate();
    const sofar = current[day - 1] ?? 0;
    const lastAtDay = previous[Math.min(day, previous.length) - 1] ?? 0;
    const lastTotal = previous[previous.length - 1] ?? 0;
    // Project with last month's shape: how far through last month's spend were we by this day?
    const projected = lastAtDay > 0 ? Math.round((sofar / lastAtDay) * lastTotal) : Math.round((sofar / day) * daysIn(now));
    return {
      current,
      previous,
      days: daysIn(now),
      budget: cat ? (this.store.budgets()[cat] ?? null) || null : null,
      sofar,
      lastAtDay,
      lastTotal,
      projected,
      diff: sofar - lastAtDay,
      day,
      month: monthName(now, 'short'),
      prevMonth: monthName(prevMonth),
    };
  });

  // ── Top merchants ──
  protected readonly merchants = computed<MerchantRow[]>(() => {
    const cat = this.focus();
    const map = new Map<string, MerchantRow>();
    for (const t of this.txns()) {
      if (!isSpend(t) || (cat ? t.category !== cat : NOT_MERCHANTS.includes(t.category))) continue;
      const m = map.get(t.title) ?? { title: t.title, category: t.category, total: 0, count: 0 };
      m.total += t.amount;
      m.count++;
      map.set(t.title, m);
    }
    return [...map.values()].sort((a, b) => b.total - a.total).slice(0, 6);
  });
  protected readonly merchantMax = computed(() => Math.max(1, ...this.merchants().map((m) => m.total)));

  // ── Budgets (monthly, so always this month) ──
  private readonly monthSpend = computed(() => this.catTotals(this.store.transactions().filter((t) => this.inRange(t, monthStart(this.now, 0), this.now))));
  protected readonly monthProgress = computed(() => this.now.getDate() / daysIn(this.now));
  protected readonly budgetRows = computed<BudgetRow[]>(() => {
    const spend = this.monthSpend();
    const rows: BudgetRow[] = [];
    for (const [cat, amount] of Object.entries(this.store.budgets()) as [CategoryId, number][]) {
      if (!amount || amount <= 0) continue;
      const spent = spend.get(cat)?.total ?? 0;
      const pct = (spent / amount) * 100;
      rows.push({
        category: cat,
        label: CATEGORIES[cat]?.label ?? cat,
        icon: CATEGORIES[cat]?.icon ?? 'wallet',
        budget: amount,
        spent,
        pct,
        status: pct > 100 ? 'over' : pct >= 80 ? 'near' : 'ok',
      });
    }
    return rows.sort((a, b) => b.pct - a.pct);
  });
  protected readonly budgetSummary = computed(() => {
    const rows = this.budgetRows();
    const budget = rows.reduce((s, r) => s + r.budget, 0);
    const spent = rows.reduce((s, r) => s + r.spent, 0);
    return { budget, spent, over: rows.filter((r) => r.status === 'over').length, pct: budget ? (spent / budget) * 100 : 0 };
  });
  protected readonly unbudgeted = computed(() => BUDGETABLE.filter((c) => !(this.store.budgets()[c]! > 0)));

  // ── Budget editor ──
  protected readonly budgetOpen = signal(false);
  protected readonly budgetCat = signal<CategoryId>('food');
  protected readonly budgetAmount = signal<number | null>(null);
  protected readonly budgetIsNew = signal(false);
  protected readonly budgetBusy = signal(false);
  protected readonly budgetOptions = computed(() => (this.budgetIsNew() ? this.unbudgeted() : BUDGETABLE));
  protected readonly budgetCurrent = computed(() => this.store.budgets()[this.budgetCat()] ?? 0);
  protected readonly budgetHelp = computed(() => {
    const cat = this.budgetCat();
    const spentNow = this.monthSpend().get(cat)?.total ?? 0;
    const months = monthlyByCategory(this.store.transactions(), cat, this.now);
    const last = months[months.length - 2] ?? 0;
    const full = months.slice(-4, -1);
    const avg = full.length ? full.reduce((s, v) => s + v, 0) / full.length : 0;
    return { spentNow, last, avg, suggested: avg > 0 ? roundTo(avg * 1.05, 500) : 0 };
  });
  protected readonly budgetPresets = computed(() => {
    const h = this.budgetHelp();
    const out: { label: string; value: number }[] = [];
    if (h.suggested) out.push({ label: 'Suggested', value: h.suggested });
    if (h.avg) out.push({ label: '3-month average', value: roundTo(h.avg, 100) });
    if (h.last) out.push({ label: `${monthName(monthStart(this.now, -1))}`, value: roundTo(h.last, 100) });
    return out.filter((p, i, a) => a.findIndex((q) => q.value === p.value) === i);
  });
  protected readonly budgetError = computed(() => {
    const v = this.budgetAmount();
    if (v == null) return 'Enter a monthly amount';
    if (v < 100) return 'Set at least ₹100';
    if (v > 1_000_000) return 'That is above ₹10,00,000 a month';
    return '';
  });
  protected readonly budgetTried = signal(false);

  protected openBudget(cat?: CategoryId | null): void {
    const isNew = !cat || !(this.store.budgets()[cat]! > 0);
    const pick = cat ?? this.unbudgeted()[0] ?? 'food';
    this.budgetIsNew.set(isNew);
    this.budgetCat.set(pick);
    const current = this.store.budgets()[pick] ?? 0;
    this.budgetAmount.set(current > 0 ? current : null);
    this.budgetTried.set(false);
    if (isNew && !current) this.budgetAmount.set(this.budgetHelp().suggested || null);
    this.budgetOpen.set(true);
  }
  protected pickBudgetCat(e: Event): void {
    const c = (e.target as HTMLSelectElement).value as CategoryId;
    this.budgetCat.set(c);
    const current = this.store.budgets()[c] ?? 0;
    this.budgetAmount.set(current > 0 ? current : this.budgetHelp().suggested || null);
  }
  protected setBudgetAmount(e: Event): void {
    const el = e.target as HTMLInputElement;
    const digits = el.value.replace(/\D/g, '').slice(0, 7);
    const n = digits ? Number(digits) : null;
    el.value = n == null ? '' : n.toLocaleString('en-IN');
    this.budgetAmount.set(n);
  }
  protected async saveBudget(): Promise<void> {
    this.budgetTried.set(true);
    if (this.budgetError() || this.budgetBusy()) return;
    const cat = this.budgetCat();
    const amount = this.budgetAmount()!;
    this.budgetBusy.set(true);
    try {
      await this.store.setBudget(cat, amount);
      this.budgetOpen.set(false);
      this.toast.success('Budget saved', `${CATEGORIES[cat].label}: ${formatINR(amount, { decimals: false })} a month.`);
    } catch {
      this.toast.error('Could not save budget', 'Please try again.');
    } finally {
      this.budgetBusy.set(false);
    }
  }
  protected async removeBudget(): Promise<void> {
    const cat = this.budgetCat();
    const previous = this.store.budgets()[cat] ?? 0;
    await this.store.setBudget(cat, 0);
    this.budgetOpen.set(false);
    this.toast.success('Budget removed', `${CATEGORIES[cat].label} no longer has a monthly limit.`, {
      label: 'Undo',
      run: () => void this.store.setBudget(cat, previous),
    });
  }

  // ── Drill-down ──
  protected readonly drill = signal<{ kind: 'category' | 'merchant'; key: string } | null>(null);
  protected readonly drillOpen = signal(false);
  protected readonly drillTxns = computed(() => {
    const d = this.drill();
    if (!d) return [];
    return this.txns()
      .filter((t) => isSpend(t) && (d.kind === 'category' ? t.category === d.key : t.title === d.key))
      .sort((a, b) => b.date.localeCompare(a.date));
  });
  protected readonly drillTitle = computed(() => {
    const d = this.drill();
    if (!d) return '';
    return d.kind === 'category' ? (CATEGORIES[d.key as CategoryId]?.label ?? d.key) : d.key;
  });
  protected readonly drillIcon = computed(() => {
    const d = this.drill();
    if (!d) return 'receipt';
    const cat = d.kind === 'category' ? (d.key as CategoryId) : this.drillTxns()[0]?.category;
    return (cat && CATEGORIES[cat]?.icon) || 'store';
  });
  protected readonly drillTotal = computed(() => this.drillTxns().reduce((s, t) => s + t.amount, 0));
  protected openDrill(kind: 'category' | 'merchant', key: string): void {
    this.drill.set({ kind, key });
    this.drillOpen.set(true);
  }

  protected readonly detailOpen = signal(false);
  protected readonly detailTxn = signal<Transaction | null>(null);
  protected openTxn(t: Transaction): void {
    this.drillOpen.set(false);
    this.detailTxn.set(t);
    this.detailOpen.set(true);
  }
  protected openInAccounts(): void {
    // Land on a pre-filtered transaction list: ?category= for categories, ?q= for merchants.
    const d = this.drill();
    this.drillOpen.set(false);
    const queryParams = !d ? {} : d.kind === 'category' ? { category: d.key } : { q: d.key };
    this.router.navigate(['/app/accounts'], { queryParams });
  }
  protected exportDrill(): void {
    const rows = this.drillTxns().map((t) => [t.date.slice(0, 10), t.title, t.subtitle, CATEGORIES[t.category]?.label ?? t.category, t.mode, t.amount, t.reference]);
    downloadCsv(`nexabank-${slug(this.drillTitle())}-${this.period()}.csv`, ['Date', 'Merchant', 'Details', 'Category', 'Mode', 'Amount (INR)', 'Reference'], rows);
    this.toast.success('CSV downloaded', `${rows.length} transactions from ${this.periodLabel()}.`);
  }

  // ── Insights ──
  protected readonly insights = computed<Insight[]>(() => {
    const out: Insight[] = [];
    const rows = this.catRows();
    const k = this.kpi();
    const prevLabel = this.prevLabel();

    // 1. Biggest mover against the comparison window (or the biggest share without one).
    const movers = rows.filter((r) => r.change != null && r.total >= 1000 && r.category !== 'rent');
    const up = [...movers].sort((a, b) => b.change! - a.change!)[0];
    const down = [...movers].sort((a, b) => a.change! - b.change!)[0];
    if (up && up.change! >= 10) {
      out.push({
        id: 'up',
        icon: 'trending-up',
        tone: 'warn',
        title: up.change! > 200 ? `${up.label} is ${changeText(up.change!)} higher` : `${up.label} is up ${changeText(up.change!)}`,
        text: `You spent ${fmt(up.total)} on ${up.label.toLowerCase()} versus ${prevLabel}. ${this.store.budgets()[up.category] ? 'Check it against your budget.' : 'A budget would help keep it in check.'}`,
        action: { label: this.store.budgets()[up.category] ? 'Edit budget' : 'Set budget', icon: 'target', run: () => this.openBudget(up.category) },
      });
    } else if (down && down.change! <= -10) {
      out.push({
        id: 'down',
        icon: 'trending-down',
        tone: 'pos',
        title: `${down.label} is down ${Math.abs(Math.round(down.change!))}%`,
        text: `Nice: ${fmt(down.total)} on ${down.label.toLowerCase()}, less than ${prevLabel}.`,
        action: { label: 'See transactions', icon: 'receipt', run: () => this.openDrill('category', down.category) },
      });
    } else if (rows[0]) {
      out.push({
        id: 'top',
        icon: 'chart-pie',
        tone: 'info',
        title: `${rows[0].label} is your biggest cost`,
        text: `${Math.round(rows[0].share)}% of everything you spent in this period went on ${rows[0].label.toLowerCase()}.`,
        action: { label: 'See transactions', icon: 'receipt', run: () => this.openDrill('category', rows[0].category) },
      });
    }

    // 2. Budgets this month.
    const over = this.budgetRows().filter((r) => r.status === 'over');
    const near = this.budgetRows().filter((r) => r.status === 'near');
    if (over.length) {
      const r = over[0];
      out.push({
        id: 'over',
        icon: 'triangle-alert',
        tone: 'neg',
        title: `${r.label} is over budget`,
        text: `${fmt(r.spent - r.budget)} over the ${fmt(r.budget)} limit, with ${daysIn(this.now) - this.now.getDate()} days of ${monthName(this.now)} to go.${over.length > 1 ? ` ${over.length - 1} more ${over.length === 2 ? 'category is' : 'categories are'} over too.` : ''}`,
        action: { label: 'Adjust budget', icon: 'pencil', run: () => this.openBudget(r.category) },
      });
    } else if (near.length) {
      const r = near[0];
      out.push({
        id: 'near',
        icon: 'circle-alert',
        tone: 'warn',
        title: `${r.label} is close to its limit`,
        text: `${Math.round(r.pct)}% of the budget is used and ${Math.round(this.monthProgress() * 100)}% of the month has gone. ${fmt(r.budget - r.spent)} left.`,
        action: { label: 'Adjust budget', icon: 'pencil', run: () => this.openBudget(r.category) },
      });
    } else if (this.budgetRows().length) {
      out.push({ id: 'ok', icon: 'circle-check', tone: 'pos', title: 'Every budget is on track', text: `You have used ${Math.round(this.budgetSummary().pct)}% of your monthly budgets so far.` });
    }

    // 3. Savings rate.
    if (k.earned > 0) {
      const good = k.rate >= 20;
      out.push({
        id: 'rate',
        icon: 'piggy-bank',
        tone: good ? 'pos' : 'warn',
        title: `You kept ${Math.round(k.rate)}% of your income`,
        text: good
          ? `${fmt(k.earned - k.spent)} was left after spending, and ${fmt(k.invested)} of it went into investments.`
          : `Aim for at least 20%. Cutting ${fmt(Math.max(0, k.earned * 0.2 - (k.earned - k.spent)))} would get you there.`,
        action: { label: 'Savings goals', icon: 'target', run: () => this.router.navigate(['/app/savings']) },
      });
    }

    // 4. Subscriptions: the same merchant and amount in each of the last three months.
    const subs = subscriptions(this.store.transactions(), this.now);
    if (subs.length) {
      const total = subs.reduce((s, x) => s + x.amount, 0);
      out.push({
        id: 'subs',
        icon: 'repeat',
        tone: 'info',
        title: `${fmt(total)} a month on subscriptions`,
        text: `${subs.map((s) => s.title).join(', ')} charge you every month. That is ${fmt(total * 12)} a year.`,
        action: { label: 'Ask Nexa', icon: 'message-circle', run: () => this.askNexa('Which of my subscriptions could I cancel?') },
      });
    }

    // 5. Weekend vs weekday, per day.
    const ww = weekendSplit(this.txns(), this.range());
    if (ww && ww.ratio >= 1.25) {
      out.push({
        id: 'weekend',
        icon: 'calendar',
        tone: 'info',
        title: `Weekends cost ${ww.ratio.toFixed(1)}× more`,
        text: `About ${fmt(ww.weekend)} per weekend day, against ${fmt(ww.weekday)} on a weekday (excluding rent and bills).`,
        action: { label: 'Ask Nexa', icon: 'message-circle', run: () => this.askNexa('How can I spend less on weekends?') },
      });
    }

    // 6. Most frequent merchant.
    const freq = [...this.merchantsAll()].sort((a, b) => b.count - a.count)[0];
    if (freq && freq.count >= 4) {
      out.push({
        id: 'freq',
        icon: 'store',
        tone: 'info',
        title: `${freq.title} is your most frequent stop`,
        text: `${freq.count} payments adding up to ${fmt(freq.total)}, about ${fmt(freq.total / freq.count)} each.`,
        action: { label: 'See payments', icon: 'receipt', run: () => this.openDrill('merchant', freq.title) },
      });
    }
    return out.slice(0, 5);
  });
  private readonly merchantsAll = computed(() => {
    const map = new Map<string, MerchantRow>();
    for (const t of this.txns()) {
      if (!isSpend(t) || t.category === 'rent' || t.category === 'transfers') continue;
      const m = map.get(t.title) ?? { title: t.title, category: t.category, total: 0, count: 0 };
      m.total += t.amount;
      m.count++;
      map.set(t.title, m);
    }
    return [...map.values()];
  });

  protected askNexa(q: string): void {
    this.router.navigate(['/app/assistant'], { queryParams: { q } });
  }

  // ── Export ──
  protected exportCsv(): void {
    const rows = this.catRows().map((r) => [r.label, Math.round(r.total), r.count, r.share.toFixed(1), r.change == null ? '' : r.change.toFixed(1)]);
    downloadCsv(`nexabank-spending-${this.period()}.csv`, ['Category', 'Spent (INR)', 'Transactions', 'Share (%)', `Change vs ${this.prevLabel() || 'previous'} (%)`], rows);
    this.toast.success('CSV downloaded', `Spending by category, ${this.periodLabel()}.`);
  }

  protected setPeriod(p: Period): void {
    this.period.set(p);
    this.hoverCat.set(null);
  }

  constructor() {
    // Deep links: ?period=this|last|3m|6m, ?category=<id>, ?budget=<id>. Applied once, then cleared.
    effect(() => {
      const ready = this.store.ready();
      const params = this.route.snapshot.queryParamMap;
      if (!ready) return;
      untracked(() => {
        const p = params.get('period');
        const c = params.get('category') as CategoryId | null;
        const b = params.get('budget');
        if (p && PERIODS.some((x) => x.id === p)) this.period.set(p as Period);
        if (c && CATEGORIES[c] && c !== 'income') this.focus.set(c);
        if (b && BUDGETABLE.includes(b as CategoryId)) this.openBudget(b as CategoryId);
        else if (b === 'new') this.openBudget(null);
        if (p || c || b) this.router.navigate([], { relativeTo: this.route, queryParams: {}, replaceUrl: true });
      });
    });
  }

  protected readonly fmt = fmt;
  protected readonly abs = Math.abs;
  protected readonly round = Math.round;
  protected readonly colorOf = categoryColor;
  protected readonly changeText = changeText;
}

const fmt = (v: number) => formatINR(Math.round(v), { decimals: false });
/** "+32%", or "3.4×" once a change passes +200% (percentages that large read as noise). */
const changeText = (pct: number) => (pct > 200 ? `${(1 + pct / 100).toFixed(1)}×` : `${Math.abs(Math.round(pct))}%`);
const slug = (s: string) => s.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '');

/** Spend in one category for each of the six months, oldest first (current month last). */
function monthlyByCategory(txns: Transaction[], cat: CategoryId, now: Date): number[] {
  const keys = monthlySummary([], 6, now).map((m) => m.key);
  const totals = new Map(keys.map((k) => [k, 0]));
  for (const t of txns) {
    if (!isSpend(t) || t.category !== cat) continue;
    const k = t.date.slice(0, 7);
    if (totals.has(k)) totals.set(k, totals.get(k)! + t.amount);
  }
  return keys.map((k) => totals.get(k)!);
}

/** Merchants charging the same amount in each of the last three full months. */
function subscriptions(txns: Transaction[], now: Date) {
  const windows = [1, 2, 3].map((i) => ({ from: monthStart(now, -i), to: monthEnd(now, -i) }));
  const seen = new Map<string, { title: string; amount: number; months: Set<number> }>();
  for (const t of txns) {
    if (!isSpend(t) || !['entertainment', 'health'].includes(t.category)) continue;
    const d = new Date(t.date);
    const w = windows.findIndex((x) => d >= x.from && d <= x.to);
    if (w < 0) continue;
    const key = `${t.title}|${t.amount}`;
    const s = seen.get(key) ?? { title: t.title, amount: t.amount, months: new Set<number>() };
    s.months.add(w);
    seen.set(key, s);
  }
  return [...seen.values()].filter((s) => s.months.size === 3).sort((a, b) => b.amount - a.amount);
}

/** Average discretionary spend per weekend day and per weekday in the window. */
function weekendSplit(txns: Transaction[], r: Range) {
  let we = 0;
  let wd = 0;
  for (const t of txns) {
    if (!isSpend(t) || ['rent', 'bills', 'transfers'].includes(t.category)) continue;
    const day = new Date(t.date).getDay();
    if (day === 0 || day === 6) we += t.amount;
    else wd += t.amount;
  }
  let weDays = 0;
  let wdDays = 0;
  for (let d = new Date(r.from); d <= r.to; d = new Date(d.getTime() + DAY)) {
    if (d.getDay() === 0 || d.getDay() === 6) weDays++;
    else wdDays++;
  }
  if (!weDays || !wdDays || !wd) return null;
  const weekend = we / weDays;
  const weekday = wd / wdDays;
  return { weekend, weekday, ratio: weekend / weekday };
}
