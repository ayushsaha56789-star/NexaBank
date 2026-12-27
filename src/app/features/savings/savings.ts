import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, inject, signal, untracked } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Account, SavingsGoal, Transaction } from '../../core/models/banking.models';
import { BankStore } from '../../core/services/bank.store';
import { StorageService } from '../../core/services/storage.service';
import { ToastService } from '../../core/services/toast.service';
import { ProgressRing } from '../../shared/charts/progress-ring';
import { TooltipDirective } from '../../shared/directives/tooltip.directive';
import { InrPipe, formatINR } from '../../shared/pipes/inr.pipe';
import { Icon } from '../../shared/ui/icon';
import { Modal } from '../../shared/ui/modal';
import { Money } from '../../shared/ui/money';
import { SuccessReceipt } from '../../shared/ui/success-receipt';
import { ReceiptRow, downloadReceipt } from '../../shared/utils/files';

type Theme = SavingsGoal['theme'];
type GoalState = 'done' | 'on-track' | 'behind' | 'overdue';

export const GOAL_THEMES: Record<Theme, { from: string; to: string; label: string }> = {
  violet: { from: '#a78bfa', to: '#6366f1', label: 'Violet' },
  mint: { from: '#34d399', to: '#0e9f8e', label: 'Mint' },
  sunset: { from: '#fb7185', to: '#f97316', label: 'Sunset' },
  ocean: { from: '#22d3ee', to: '#3b82f6', label: 'Ocean' },
  gold: { from: '#f7d27a', to: '#b8862f', label: 'Gold' },
};

const GOAL_ICONS = ['plane', 'house', 'laptop', 'car', 'graduation-cap', 'heart-pulse', 'gift', 'shield-check', 'gem', 'smartphone', 'party-popper', 'piggy-bank'];

/** Interest slabs for regular deposits (p.a.). Senior citizens get +0.50%. */
export const FD_SLABS: { min: number; max: number; rate: number; label: string }[] = [
  { min: 6, max: 11, rate: 6.5, label: '6–11 months' },
  { min: 12, max: 14, rate: 6.9, label: '12–14 months' },
  { min: 15, max: 15, rate: 7.25, label: '444 days special' },
  { min: 16, max: 23, rate: 7.0, label: '16–23 months' },
  { min: 24, max: 35, rate: 7.1, label: '2–3 years' },
  { min: 36, max: 60, rate: 6.75, label: '3–5 years' },
];
const SENIOR_BONUS = 0.5;
const FD_MIN = 10_000;
const FD_MAX = 10_00_000;
const FUND_MAX = 2_00_000;
const DAY = 86_400_000;

export function fdRate(months: number, senior = false): number {
  const slab = FD_SLABS.find((s) => months >= s.min && months <= s.max) ?? FD_SLABS[0];
  return +(slab.rate + (senior ? SENIOR_BONUS : 0)).toFixed(2);
}
/** Quarterly compounding, same formula as the mock API. */
export function fdMaturity(principal: number, months: number, rate: number): number {
  return Math.round(principal * Math.pow(1 + rate / 400, months / 3) * 100) / 100;
}

interface RoundUpRules {
  roundUps: boolean;
  multiple: 10 | 50 | 100;
  roundUpGoal: string;
  sweep: boolean;
  sweepPct: number;
  sweepGoal: string;
}

interface GoalDraft {
  id: string | null;
  name: string;
  icon: string;
  theme: Theme;
  target: number | null;
  targetDate: string;
  monthly: number | null;
}

@Component({
  selector: 'nx-savings',
  imports: [DatePipe, RouterLink, Icon, Modal, Money, ProgressRing, SuccessReceipt, TooltipDirective, InrPipe],
  templateUrl: './savings.html',
  styleUrl: './savings.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class SavingsPage {
  protected readonly store = inject(BankStore);
  private readonly toast = inject(ToastService);
  private readonly storage = inject(StorageService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  protected readonly themes = GOAL_THEMES;
  protected readonly themeKeys = Object.keys(GOAL_THEMES) as Theme[];
  protected readonly icons = GOAL_ICONS;
  protected readonly slabs = FD_SLABS;
  protected readonly today = new Date();

  // ── Summary ──
  protected readonly goals = computed(() => {
    const order: Record<GoalState, number> = { overdue: 0, behind: 1, 'on-track': 2, done: 3 };
    return [...this.store.goals()].sort((a, b) => order[this.state(a)] - order[this.state(b)] || +new Date(a.targetDate) - +new Date(b.targetDate));
  });
  protected readonly goalsSaved = computed(() => this.store.goals().reduce((s, g) => s + g.saved, 0));
  protected readonly goalsTarget = computed(() => this.store.goals().reduce((s, g) => s + g.target, 0));
  protected readonly fdTotal = computed(() => this.store.deposits().reduce((s, a) => s + a.balance, 0));
  protected readonly totalSaved = computed(() => this.goalsSaved() + this.fdTotal());
  protected readonly overallProgress = computed(() => (this.goalsTarget() ? Math.min(1, this.goalsSaved() / this.goalsTarget()) : 0));
  protected readonly monthlyPlan = computed(() => this.store.goals().filter((g) => g.saved < g.target).reduce((s, g) => s + g.monthly, 0));
  protected readonly fdInterest = computed(() => this.store.deposits().reduce((s, a) => s + ((a.maturityAmount ?? a.balance) - a.balance), 0));

  // ── Goal helpers ──
  protected monthsLeft(g: SavingsGoal): number {
    const ms = +new Date(g.targetDate) - Date.now();
    return Math.max(0, Math.ceil(ms / (30.44 * DAY)));
  }
  protected remaining(g: SavingsGoal): number {
    return Math.max(0, g.target - g.saved);
  }
  protected progress(g: SavingsGoal): number {
    return g.target ? Math.min(1, g.saved / g.target) : 0;
  }
  protected needed(g: SavingsGoal): number {
    const m = this.monthsLeft(g);
    return m ? Math.ceil(this.remaining(g) / m) : this.remaining(g);
  }
  protected state(g: SavingsGoal): GoalState {
    if (g.saved >= g.target) return 'done';
    if (+new Date(g.targetDate) < Date.now()) return 'overdue';
    return g.monthly >= this.needed(g) ? 'on-track' : 'behind';
  }
  protected readonly stateLabel: Record<GoalState, string> = { done: 'Goal reached', 'on-track': 'On track', behind: 'Needs a boost', overdue: 'Past target date' };
  protected readonly stateBadge: Record<GoalState, string> = { done: 'success', 'on-track': 'brand', behind: 'warn', overdue: 'danger' };
  protected grad(t: Theme): string {
    return `linear-gradient(135deg, ${GOAL_THEMES[t].from}, ${GOAL_THEMES[t].to})`;
  }
  protected inr(v: number): string {
    return formatINR(v, { decimals: false });
  }
  protected accountLabel(a: Account | undefined): string {
    return a ? `${a.name} ••••${a.number.slice(-4)}` : '';
  }

  // ── Goal detail ──
  protected readonly detailId = signal<string | null>(null);
  protected readonly detail = computed(() => this.store.goals().find((g) => g.id === this.detailId()) ?? null);
  protected readonly detailOpen = computed(() => !!this.detail());
  protected readonly detailTxns = computed(() => {
    const g = this.detail();
    return g ? this.store.transactions().filter((t) => t.title === g.name && t.category === 'investments').slice(0, 5) : [];
  });
  protected setDetailOpen(open: boolean): void {
    if (!open) this.detailId.set(null);
  }

  // ── Add money to a goal ──
  protected readonly fundOpen = signal(false);
  protected readonly fundGoalId = signal('');
  protected readonly fundGoal = computed(() => this.store.goals().find((g) => g.id === this.fundGoalId()) ?? null);
  protected readonly fundAmount = signal<number | null>(null);
  protected readonly fundFrom = signal('');
  protected readonly fundBusy = signal(false);
  protected readonly fundError = signal('');
  protected readonly fundDone = signal<Transaction | null>(null);
  protected readonly fundQuick = computed(() => {
    const g = this.fundGoal();
    const base = [1000, 5000, 10000];
    return g && g.monthly ? [...new Set([...base, g.monthly])].sort((a, b) => a - b) : base;
  });
  protected readonly fundValidation = computed(() => {
    const amount = this.fundAmount() ?? 0;
    const acc = this.store.accountById(this.fundFrom());
    const g = this.fundGoal();
    if (!amount) return '';
    if (amount > FUND_MAX) return `You can move up to ${this.inr(FUND_MAX)} at a time.`;
    if (acc && amount > acc.balance) return `Insufficient balance in ${acc.name}. Available: ${formatINR(acc.balance)}.`;
    if (g && amount > this.remaining(g)) return `Only ${this.inr(this.remaining(g))} left to reach this goal.`;
    return '';
  });

  protected openFund(g: SavingsGoal, ev?: Event): void {
    ev?.stopPropagation();
    this.fundGoalId.set(g.id);
    this.fundAmount.set(null);
    this.fundFrom.set(this.store.primaryAccount()?.id ?? this.store.liquidAccounts()[0]?.id ?? '');
    this.fundError.set('');
    this.fundDone.set(null);
    this.detailId.set(null);
    this.fundOpen.set(true);
  }
  protected setFundAmount(e: Event): void {
    const v = (e.target as HTMLInputElement).value.replace(/[^\d]/g, '');
    this.fundAmount.set(v ? Number(v) : null);
    this.fundError.set('');
  }
  protected pickFund(v: number): void {
    this.fundAmount.set(v);
    this.fundError.set('');
  }
  protected async submitFund(): Promise<void> {
    const g = this.fundGoal();
    const amount = this.fundAmount() ?? 0;
    if (!g) return;
    if (amount <= 0) return this.fundError.set('Enter an amount greater than zero.');
    const err = this.fundValidation();
    if (err) return this.fundError.set(err);
    this.fundBusy.set(true);
    this.fundError.set('');
    try {
      await this.store.fundGoal(g.id, amount, this.fundFrom());
      const t = this.store.transactions()[0];
      this.fundDone.set(t);
      const updated = this.store.goals().find((x) => x.id === g.id);
      const reached = !!updated && updated.saved >= updated.target;
      void this.store.notify({
        kind: 'info',
        title: reached ? `${g.name}: goal reached!` : `${this.inr(amount)} added to ${g.name}`,
        body: reached ? `You saved ${this.inr(updated!.target)}. Time to celebrate.` : `${Math.round(this.progress(updated ?? g) * 100)}% of ${this.inr(g.target)} saved.`,
        link: '/app/savings?goal=' + g.id,
      });
    } catch (e) {
      this.fundError.set(e instanceof Error ? e.message : 'Something went wrong. Please try again.');
    } finally {
      this.fundBusy.set(false);
    }
  }
  protected fundRows(t: Transaction): ReceiptRow[] {
    const g = this.fundGoal();
    return [
      { label: 'Goal', value: g?.name ?? t.title },
      { label: 'From', value: this.accountLabel(this.store.accountById(t.accountId)) },
      ...(g ? [{ label: 'Progress', value: `${this.inr(g.saved)} of ${this.inr(g.target)} (${Math.round(this.progress(g) * 100)}%)` }] : []),
    ];
  }
  protected fundReceipt(t: Transaction): void {
    downloadReceipt({ title: 'Moved to savings goal', amount: t.amount, direction: 'debit', status: t.status, reference: t.reference, date: t.date, rows: this.fundRows(t) });
    this.toast.success('Receipt downloaded', 'Open it and press Ctrl + P to save as PDF.');
  }

  // ── Create / edit goal ──
  protected readonly editOpen = signal(false);
  protected readonly draft = signal<GoalDraft>(this.blankDraft());
  protected readonly draftTouched = signal(false);
  protected readonly editBusy = signal(false);
  protected readonly minDate = new Date(Date.now() + 30 * DAY).toISOString().slice(0, 10);
  protected readonly draftErrors = computed(() => {
    const d = this.draft();
    const existing = d.id ? this.store.goals().find((g) => g.id === d.id) : null;
    return {
      name: !d.name.trim() ? 'Give your goal a name' : d.name.trim().length > 32 ? 'Keep it under 32 characters' : '',
      target: !d.target ? 'Enter a target amount' : d.target < 1000 ? 'Target must be at least ₹1,000' : d.target > 5_00_00_000 ? 'Target can be up to ₹5 crore' : existing && d.target < existing.saved ? `You have already saved ${this.inr(existing.saved)}` : '',
      date: !d.targetDate ? 'Pick a target date' : d.targetDate < this.minDate ? 'Pick a date at least a month away' : '',
      monthly: d.monthly != null && d.target != null && d.monthly > d.target ? 'Monthly saving cannot exceed the target' : '',
    };
  });
  protected readonly draftValid = computed(() => Object.values(this.draftErrors()).every((e) => !e));
  protected readonly draftSuggestion = computed(() => {
    const d = this.draft();
    if (!d.target || !d.targetDate) return 0;
    const existing = d.id ? this.store.goals().find((g) => g.id === d.id) : null;
    const left = Math.max(0, d.target - (existing?.saved ?? 0));
    const months = Math.max(1, Math.ceil((+new Date(d.targetDate) - Date.now()) / (30.44 * DAY)));
    return Math.ceil(left / months / 100) * 100;
  });

  private blankDraft(): GoalDraft {
    const d = new Date();
    d.setFullYear(d.getFullYear() + 1);
    return { id: null, name: '', icon: 'plane', theme: 'violet', target: null, targetDate: d.toISOString().slice(0, 10), monthly: null };
  }
  protected openCreate(): void {
    this.draft.set(this.blankDraft());
    this.draftTouched.set(false);
    this.editOpen.set(true);
  }
  protected openEdit(g: SavingsGoal, ev?: Event): void {
    ev?.stopPropagation();
    this.detailId.set(null);
    this.draft.set({ id: g.id, name: g.name, icon: g.icon, theme: g.theme, target: g.target, targetDate: g.targetDate.slice(0, 10), monthly: g.monthly });
    this.draftTouched.set(false);
    this.editOpen.set(true);
  }
  protected patchDraft(patch: Partial<GoalDraft>): void {
    this.draft.update((d) => ({ ...d, ...patch }));
  }
  protected numFrom(e: Event): number | null {
    const v = (e.target as HTMLInputElement).value.replace(/[^\d]/g, '');
    return v ? Number(v) : null;
  }
  protected textFrom(e: Event): string {
    return (e.target as HTMLInputElement).value;
  }
  protected async saveDraft(): Promise<void> {
    this.draftTouched.set(true);
    if (!this.draftValid()) return;
    const d = this.draft();
    const existing = d.id ? this.store.goals().find((g) => g.id === d.id) : null;
    const goal: SavingsGoal = {
      id: d.id ?? 'g-' + Date.now().toString(36),
      name: d.name.trim(),
      icon: d.icon,
      theme: d.theme,
      target: d.target!,
      saved: existing?.saved ?? 0,
      targetDate: d.targetDate,
      monthly: d.monthly ?? this.draftSuggestion(),
      createdOn: existing?.createdOn ?? new Date().toISOString().slice(0, 10),
    };
    this.editBusy.set(true);
    try {
      await this.store.saveGoal(goal);
      this.editOpen.set(false);
      if (existing) {
        this.toast.success('Goal updated', `${goal.name} now targets ${this.inr(goal.target)}.`);
      } else {
        this.toast.success('Goal created', `Add money any time to start ${goal.name}.`, { label: 'Add money', run: () => this.openFund(goal) });
        void this.store.notify({ kind: 'info', title: `New goal: ${goal.name}`, body: `Target ${this.inr(goal.target)} by ${new Date(goal.targetDate).toLocaleDateString('en-IN', { month: 'short', year: 'numeric' })}.`, link: '/app/savings?goal=' + goal.id });
      }
    } catch (e) {
      this.toast.error('Could not save goal', e instanceof Error ? e.message : 'Please try again.');
    } finally {
      this.editBusy.set(false);
    }
  }

  // ── Delete goal ──
  protected readonly deleteId = signal<string | null>(null);
  protected readonly deleteGoal = computed(() => this.store.goals().find((g) => g.id === this.deleteId()) ?? null);
  protected readonly deleteOpen = signal(false);
  protected readonly deleteBusy = signal(false);
  protected askDelete(g: SavingsGoal, ev?: Event): void {
    ev?.stopPropagation();
    this.detailId.set(null);
    this.deleteId.set(g.id);
    this.deleteOpen.set(true);
  }
  protected async confirmDelete(): Promise<void> {
    const g = this.deleteGoal();
    if (!g) return;
    this.deleteBusy.set(true);
    try {
      const primary = this.store.primaryAccount();
      await this.store.deleteGoal(g.id, g.saved > 0 ? primary?.id : undefined);
      this.deleteOpen.set(false);
      this.toast.success('Goal deleted', g.saved > 0 && primary ? `${this.inr(g.saved)} moved back to ${primary.name}.` : `${g.name} was removed.`);
    } catch (e) {
      this.toast.error('Could not delete goal', e instanceof Error ? e.message : 'Please try again.');
    } finally {
      this.deleteBusy.set(false);
    }
  }

  // ── Auto-save rules ──
  protected readonly rules = this.storage.persisted<RoundUpRules>('savings-rules', {
    roundUps: true,
    multiple: 10,
    roundUpGoal: 'g1',
    sweep: false,
    sweepPct: 10,
    sweepGoal: 'g2',
  });
  protected readonly multiples = [10, 50, 100] as const;
  protected readonly roundUpStats = computed(() => {
    const r = this.rules();
    const now = new Date();
    const start = new Date(now.getFullYear(), now.getMonth(), 1).getTime();
    const spends = this.store
      .transactions()
      .filter((t) => t.type === 'debit' && t.status === 'success' && !['investments', 'bills', 'transfers', 'rent'].includes(t.category) && +new Date(t.date) >= start);
    const total = spends.reduce((s, t) => {
      const up = Math.ceil(t.amount / r.multiple) * r.multiple - t.amount;
      return s + (up === 0 ? 0 : up);
    }, 0);
    const example = spends.find((t) => t.amount % r.multiple !== 0);
    return { count: spends.length, total: Math.round(total), example };
  });
  protected readonly lastSalary = computed(() => this.store.transactions().find((t) => t.type === 'credit' && t.category === 'income' && /salary/i.test(t.title + t.subtitle)));
  protected readonly sweepAmount = computed(() => Math.round(((this.lastSalary()?.amount ?? 0) * this.rules().sweepPct) / 100));
  protected roundedUp(amount: number): number {
    return Math.ceil(amount / this.rules().multiple) * this.rules().multiple;
  }
  protected goalName(id: string): string {
    return this.store.goals().find((g) => g.id === id)?.name ?? 'a goal';
  }
  protected setRule<K extends keyof RoundUpRules>(key: K, value: RoundUpRules[K], announce = true): void {
    this.rules.update((r) => ({ ...r, [key]: value }));
    if (!announce) return;
    const r = this.rules();
    if (key === 'roundUps') {
      this.toast.success(value ? 'Round-ups switched on' : 'Round-ups paused', value ? `Spare change goes to ${this.goalName(r.roundUpGoal)}.` : 'You can switch them back on any time.');
    } else if (key === 'sweep') {
      this.toast.success(value ? 'Salary sweep switched on' : 'Salary sweep paused', value ? `${r.sweepPct}% of each salary goes to ${this.goalName(r.sweepGoal)}.` : 'Your salary will stay in your account.');
    } else {
      this.toast.info('Auto-save rule updated');
    }
  }
  protected readonly ruleGoals = computed(() => this.store.goals().filter((g) => g.saved < g.target));

  // ── FD calculator ──
  protected readonly calcPrincipal = signal(1_00_000);
  protected readonly calcMonths = signal(15);
  protected readonly calcSenior = signal(false);
  protected readonly calcRate = computed(() => fdRate(this.calcMonths(), this.calcSenior()));
  protected readonly calcMaturity = computed(() => fdMaturity(this.calcPrincipal(), this.calcMonths(), this.calcRate()));
  protected readonly calcInterest = computed(() => this.calcMaturity() - this.calcPrincipal());
  protected readonly calcShare = computed(() => this.calcPrincipal() / this.calcMaturity());
  protected readonly calcYield = computed(() => (Math.pow(1 + this.calcRate() / 400, 4) - 1) * 100);
  protected readonly calcDate = computed(() => {
    const d = new Date();
    d.setMonth(d.getMonth() + this.calcMonths());
    return d;
  });
  protected readonly principalFill = computed(() => ((this.calcPrincipal() - FD_MIN) / (FD_MAX - FD_MIN)) * 100 + '%');
  protected readonly monthsFill = computed(() => ((this.calcMonths() - 6) / 54) * 100 + '%');
  protected readonly tenurePresets = [6, 12, 15, 24, 36, 60];
  protected readonly bestSlab = FD_SLABS.reduce((a, b) => (b.rate > a.rate ? b : a));
  protected fdRateFor(m: number): number {
    return fdRate(m, this.calcSenior());
  }
  protected tenureLabel(m: number): string {
    if (m === 15) return '444 days';
    if (m % 12 === 0) return `${m / 12} yr${m > 12 ? 's' : ''}`;
    return `${m} mo`;
  }
  protected setPrincipal(e: Event): void {
    this.calcPrincipal.set(Number((e.target as HTMLInputElement).value));
  }
  protected setMonths(e: Event): void {
    this.calcMonths.set(Number((e.target as HTMLInputElement).value));
  }
  protected setPrincipalText(e: Event): void {
    const v = this.numFrom(e);
    if (v != null) this.calcPrincipal.set(Math.min(FD_MAX, Math.max(0, v)));
  }
  protected clampPrincipal(): void {
    this.calcPrincipal.update((v) => Math.min(FD_MAX, Math.max(FD_MIN, Math.round(v / 1000) * 1000)));
  }

  // ── Open FD ──
  protected readonly fdOpen = signal(false);
  protected readonly fdFrom = signal('');
  protected readonly fdAgree = signal(false);
  protected readonly fdBusy = signal(false);
  protected readonly fdError = signal('');
  protected readonly fdDone = signal<{ deposit: Account; txn: Transaction } | null>(null);
  protected readonly fdValidation = computed(() => {
    const p = this.calcPrincipal();
    const acc = this.store.accountById(this.fdFrom());
    if (p < FD_MIN) return `The minimum deposit is ${this.inr(FD_MIN)}.`;
    if (p > FD_MAX) return `You can open up to ${this.inr(FD_MAX)} online. Visit a branch for more.`;
    if (acc && p > acc.balance) return `Insufficient balance in ${acc.name}. Available: ${formatINR(acc.balance)}.`;
    return '';
  });
  protected openFd(): void {
    this.clampPrincipal();
    const liquid = this.store.liquidAccounts();
    const best = [...liquid].sort((a, b) => b.balance - a.balance)[0];
    this.fdFrom.set(this.store.primaryAccount()?.id ?? best?.id ?? '');
    this.fdAgree.set(false);
    this.fdError.set('');
    this.fdDone.set(null);
    this.fdOpen.set(true);
  }
  protected async submitFd(): Promise<void> {
    const err = this.fdValidation();
    if (err) return this.fdError.set(err);
    if (!this.fdAgree()) return this.fdError.set('Please accept the deposit terms to continue.');
    this.fdBusy.set(true);
    this.fdError.set('');
    try {
      const deposit = await this.store.openFixedDeposit(this.calcPrincipal(), this.calcMonths(), this.calcRate(), this.fdFrom());
      this.fdDone.set({ deposit, txn: this.store.transactions()[0] });
    } catch (e) {
      this.fdError.set(e instanceof Error ? e.message : 'Something went wrong. Please try again.');
    } finally {
      this.fdBusy.set(false);
    }
  }
  protected fdRows(d: Account, t: Transaction): ReceiptRow[] {
    return [
      { label: 'Deposit', value: `${d.name} ••••${d.number.slice(-4)}` },
      { label: 'Interest rate', value: `${d.interestRate}% p.a. · compounded quarterly` },
      { label: 'Maturity amount', value: formatINR(d.maturityAmount ?? d.balance) },
      { label: 'Matures on', value: new Date(d.maturityDate ?? Date.now()).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' }) },
      { label: 'Debited from', value: this.accountLabel(this.store.accountById(t.accountId)) },
    ];
  }
  protected fdReceipt(d: Account, t: Transaction): void {
    downloadReceipt({ title: 'Fixed Deposit opened', amount: t.amount, direction: 'debit', status: t.status, reference: t.reference, date: t.date, rows: this.fdRows(d, t) });
    this.toast.success('Receipt downloaded', 'Open it and press Ctrl + P to save as PDF.');
  }
  protected viewDeposit(d: Account): void {
    this.fdOpen.set(false);
    this.router.navigate(['/app/accounts'], { queryParams: { account: d.id } });
  }
  protected fdProgress(a: Account): number {
    if (!a.maturityDate) return 0;
    const start = +new Date(a.openedOn);
    const end = +new Date(a.maturityDate);
    return Math.min(1, Math.max(0, (Date.now() - start) / (end - start)));
  }

  constructor() {
    effect(() => {
      if (!this.store.ready()) return;
      const params = this.route.snapshot.queryParamMap;
      untracked(() => {
        const goal = params.get('goal');
        const handled = params.has('fd') || params.has('new') || !!goal;
        if (params.get('fd') === '1') this.openFd();
        else if (params.get('new') === '1') this.openCreate();
        else if (goal) {
          if (this.store.goals().some((g) => g.id === goal)) this.detailId.set(goal);
          else this.toast.error('Goal not found', 'It may have been deleted.');
        }
        if (handled) this.router.navigate([], { relativeTo: this.route, queryParams: {}, replaceUrl: true });
      });
    });
  }
}
