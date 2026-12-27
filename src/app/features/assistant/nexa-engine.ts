import { CATEGORIES } from '../../core/data/categories';
import { HELP_ARTICLES } from '../../core/data/help-articles';
import {
  Account,
  BankCard,
  Biller,
  CategoryId,
  Payee,
  SavingsGoal,
  Transaction,
  UpiContact,
  UserProfile,
} from '../../core/models/banking.models';
import { categoryTotals, isIncome, isSpend, pctChange, startOfMonth, topMerchants } from '../../core/services/insights';
import { formatINR } from '../../shared/pipes/inr.pipe';

/**
 * Nexa AI: a small rule-based assistant. Everything runs in the browser
 * against the customer's (mock) data. No external model or API is called.
 */

export type Tone = 'pos' | 'neg' | 'warn' | 'brand' | 'info';

export type Block =
  /** Plain paragraph. `**bold**` is supported. */
  | { kind: 'text'; text: string }
  | { kind: 'stats'; items: { label: string; value: string; tone?: Tone }[] }
  | { kind: 'bars'; items: { label: string; value: string; pct: number; tone?: Tone; meta?: string }[] }
  | { kind: 'list'; items: { icon: string; title: string; meta: string; value?: string; tone?: Tone; link?: string }[] }
  | { kind: 'steps'; items: string[] }
  | { kind: 'note'; tone: 'info' | 'warn' | 'success' | 'danger'; text: string };

export interface NexaAction {
  label: string;
  icon: string;
  /** In-app URL, query string included. */
  link?: string;
  /** Or ask a follow-up question. */
  ask?: string;
  primary?: boolean;
}

export interface NexaAnswer {
  intent: string;
  blocks: Block[];
  actions: NexaAction[];
  followUps: string[];
}

export interface NexaContext {
  profile: UserProfile | null;
  accounts: Account[];
  transactions: Transaction[];
  payees: Payee[];
  cards: BankCard[];
  billers: Biller[];
  goals: SavingsGoal[];
  upiContacts: UpiContact[];
  budgets: Partial<Record<CategoryId, number>>;
  now: Date;
}

/** The intents Nexa understands (shown in the side panel and used by tests). */
export const INTENTS = [
  'greeting',
  'capabilities',
  'thanks',
  'balance',
  'spending',
  'spending-why',
  'merchants',
  'subscriptions',
  'income',
  'budgets',
  'bills',
  'autopay',
  'credit-card',
  'goals',
  'fd',
  'transactions',
  'pay-someone',
  'recharge',
  'howto-transfer',
  'howto-upi',
  'howto-payee',
  'howto-fd',
  'howto-statement',
  'freeze-card',
  'tips',
  'security',
  'help-article',
  'fallback',
] as const;

// ───────────────────────── helpers ─────────────────────────

const DAY = 86_400_000;
const inr = (v: number) => formatINR(Math.round(v), { decimals: false });
const inrc = (v: number) => formatINR(v, { compact: true });
const pct = (v: number) => `${Math.abs(Math.round(v))}%`;
const date = (d: string | Date) => new Date(d).toLocaleDateString('en-IN', { day: 'numeric', month: 'short' });
const dateY = (d: string | Date) => new Date(d).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });
const monthName = (d: Date) => d.toLocaleDateString('en-IN', { month: 'long' });
const daysUntil = (d: string, now: Date) => Math.ceil((new Date(d).setHours(0, 0, 0, 0) - new Date(now).setHours(0, 0, 0, 0)) / DAY);
const andList = (xs: string[]) => (xs.length < 2 ? xs.join('') : xs.slice(0, -1).join(', ') + ' and ' + xs[xs.length - 1]);
const clamp = (v: number, lo = 0, hi = 100) => Math.max(lo, Math.min(hi, v));
const last4 = (n: string) => '••' + n.slice(-4);

function dueLabel(d: string, now: Date): string {
  const n = daysUntil(d, now);
  if (n < 0) return `overdue by ${-n} day${n === -1 ? '' : 's'}`;
  if (n === 0) return 'due today';
  if (n === 1) return 'due tomorrow';
  return `due in ${n} days`;
}

const CATEGORY_ALIASES: [CategoryId, RegExp][] = [
  ['food', /\b(food|dining|restaurants?|eating out|swiggy|zomato|delivery|takeaway|cafe|coffee)\b/],
  ['groceries', /\b(grocer(y|ies)|bigbasket|blinkit|zepto|vegetables|supermarket)\b/],
  ['shopping', /\b(shopping|amazon|flipkart|myntra|clothes|fashion|electronics)\b/],
  ['travel', /\b(travel|flights?|trains?|uber|ola|cabs?|rides?|metro|trips?|commute)\b/],
  ['entertainment', /\b(entertainment|movies?|netflix|spotify|ott|streaming)\b/],
  ['rent', /\brent\b/],
  ['health', /\b(health|medicines?|pharmacy|gym|fitness|doctor|hospital)\b/],
  ['fuel', /\b(fuel|petrol|diesel)\b/],
  ['bills', /\b(utilities|utility)\b/],
  ['investments', /\b(invest(ments?|ing)?|sip|mutual funds?)\b/],
];

function detectCategory(q: string): CategoryId | null {
  for (const [id, re] of CATEGORY_ALIASES) if (re.test(q)) return id;
  if (/\bbills?\b/.test(q) && /\b(spend|spent|spending)\b/.test(q)) return 'bills';
  return null;
}

interface Period {
  label: string;
  from: Date;
  to: Date;
  /** Same-length window to compare against. */
  prevFrom: Date;
  prevTo: Date;
  prevLabel: string;
}

function detectPeriod(q: string, now: Date): Period {
  if (/\b(last|previous) month\b/.test(q)) {
    const from = startOfMonth(-1, now);
    const to = new Date(startOfMonth(0, now).getTime() - 1);
    return { label: monthName(from), from, to, prevFrom: startOfMonth(-2, now), prevTo: new Date(from.getTime() - 1), prevLabel: monthName(startOfMonth(-2, now)) };
  }
  if (/\b(this|last|past) week\b|\b7 days\b/.test(q)) {
    const from = new Date(now.getTime() - 7 * DAY);
    return { label: 'the last 7 days', from, to: now, prevFrom: new Date(now.getTime() - 14 * DAY), prevTo: from, prevLabel: 'the week before' };
  }
  const from = startOfMonth(0, now);
  const prevFrom = startOfMonth(-1, now);
  // Same point last month, so the comparison is fair mid-month.
  const prevTo = new Date(prevFrom.getFullYear(), prevFrom.getMonth(), Math.min(now.getDate(), new Date(now.getFullYear(), now.getMonth(), 0).getDate()), 23, 59, 59);
  return { label: `${monthName(now)} so far`, from, to: now, prevFrom, prevTo, prevLabel: `the same point in ${monthName(prevFrom)}` };
}

const inRange = (t: Transaction, from: Date, to: Date) => {
  const d = new Date(t.date);
  return d >= from && d <= to;
};
const spendIn = (txns: Transaction[], from: Date, to: Date, cat?: CategoryId) =>
  txns.filter((t) => isSpend(t) && inRange(t, from, to) && (!cat || t.category === cat)).reduce((s, t) => s + t.amount, 0);

function goalStatus(g: SavingsGoal, now: Date) {
  const left = Math.max(0, g.target - g.saved);
  const months = Math.max(0, (new Date(g.targetDate).getTime() - now.getTime()) / (30.44 * DAY));
  const needed = left === 0 ? 0 : months < 0.5 ? left : left / months;
  const state: 'done' | 'overdue' | 'on-track' | 'behind' =
    left === 0 ? 'done' : months <= 0 ? 'overdue' : g.monthly >= needed ? 'on-track' : 'behind';
  return { left, months, needed, state, pct: g.target ? (g.saved / g.target) * 100 : 0 };
}

const STOP = new Set(
  'a an the my me i to of for on in at is was were did do does how what when where which who why much many can could should would please show tell find search look up payment payments paid pay transaction transactions last recent latest money from with and or any this that it'.split(
    ' ',
  ),
);

// ───────────────────────── intents ─────────────────────────

type Handler = (q: string, ctx: NexaContext) => NexaAnswer;

const ans = (intent: string, blocks: Block[], actions: NexaAction[] = [], followUps: string[] = []): NexaAnswer => ({ intent, blocks, actions, followUps });

const greeting: Handler = (_q, ctx) => {
  const h = ctx.now.getHours();
  const part = h < 12 ? 'Good morning' : h < 17 ? 'Good afternoon' : 'Good evening';
  const due = ctx.billers.filter((b) => b.status !== 'paid').length;
  return ans(
    'greeting',
    [
      { kind: 'text', text: `${part}, ${ctx.profile?.firstName ?? 'there'}! I'm **Nexa**, your money assistant.` },
      {
        kind: 'text',
        text: `I can check your balances, explain your spending, keep an eye on bills and goals, and walk you through anything in the app.${due ? ` Heads up: you have **${due} bill${due === 1 ? '' : 's'}** waiting.` : ''}`,
      },
    ],
    [],
    ['What’s my balance?', 'How much did I spend this month?', 'Which bills are due?'],
  );
};

const capabilities: Handler = () =>
  ans(
    'capabilities',
    [
      { kind: 'text', text: 'Here’s what I can help with. Just ask in your own words:' },
      {
        kind: 'list',
        items: [
          { icon: 'wallet', title: 'Balances & net worth', meta: '“How much money do I have?”' },
          { icon: 'chart-pie', title: 'Spending, merchants & budgets', meta: '“Where did my money go this month?”' },
          { icon: 'receipt', title: 'Bills, AutoPay & recharges', meta: '“Which bills are due?”' },
          { icon: 'credit-card', title: 'Credit card due & usage', meta: '“When is my card bill due?”' },
          { icon: 'piggy-bank', title: 'Goals & fixed deposits', meta: '“How are my savings goals doing?”' },
          { icon: 'send', title: 'Payments & how-tos', meta: '“Send ₹2,000 to Priya”, “How do I use UPI?”' },
          { icon: 'shield-check', title: 'Safety & fraud', meta: '“I see a payment I don’t recognise”' },
        ],
      },
      { kind: 'note', tone: 'info', text: 'I’m a demo assistant. I read your sample data in this browser and never move money myself — every payment is confirmed by you.' },
    ],
    [],
    ['Give me tips to save more', 'Show my recent transactions', 'Am I within budget?'],
  );

const thanks: Handler = () =>
  ans('thanks', [{ kind: 'text', text: 'Happy to help! Anything else you’d like to check?' }], [], ['How are my savings goals doing?', 'Any tips to save more?']);

const balance: Handler = (_q, ctx) => {
  const liquid = ctx.accounts.filter((a) => a.type !== 'fixed-deposit');
  const fds = ctx.accounts.filter((a) => a.type === 'fixed-deposit');
  const cash = liquid.reduce((s, a) => s + a.balance, 0);
  const fd = fds.reduce((s, a) => s + a.balance, 0);
  const goals = ctx.goals.reduce((s, g) => s + g.saved, 0);
  const card = ctx.cards.find((c) => c.kind === 'credit');
  return ans(
    'balance',
    [
      {
        kind: 'text',
        text: `You have **${inr(cash)}** across ${liquid.length} account${liquid.length === 1 ? '' : 's'}. Add ${inr(fd)} in fixed deposits and ${inr(goals)} in savings goals, and your total savings come to **${inr(cash + fd + goals)}**.`,
      },
      {
        kind: 'list',
        items: ctx.accounts.map((a) => ({
          icon: a.type === 'fixed-deposit' ? 'vault' : a.type === 'salary' ? 'wallet' : 'landmark',
          title: a.name,
          meta: `${a.type === 'fixed-deposit' ? 'Fixed deposit' : a.type === 'salary' ? 'Salary account' : a.type === 'current' ? 'Current account' : 'Savings account'} · ${last4(a.number)}${a.primary ? ' · Primary' : ''}`,
          value: inr(a.balance),
          link: `/app/accounts?account=${a.id}`,
        })),
      },
      ...(card ? [{ kind: 'note' as const, tone: 'info' as const, text: `Your credit card has ${inr(card.used)} outstanding, which isn’t included above.` }] : []),
    ],
    [
      { label: 'View accounts', icon: 'landmark', link: '/app/accounts', primary: true },
      { label: 'Add money', icon: 'plus', link: '/app/accounts?add=1' },
    ],
    ['How much did I spend this month?', 'When does my FD mature?'],
  );
};

const spending: Handler = (q, ctx) => {
  const p = detectPeriod(q, ctx.now);
  const cat = detectCategory(q);
  const tx = ctx.transactions;

  if (cat) {
    const label = CATEGORIES[cat].label;
    const now = spendIn(tx, p.from, p.to, cat);
    const before = spendIn(tx, p.prevFrom, p.prevTo, cat);
    const count = tx.filter((t) => isSpend(t) && t.category === cat && inRange(t, p.from, p.to)).length;
    const budget = ctx.budgets[cat];
    const merchants = topMerchants(
      tx.filter((t) => t.category === cat && inRange(t, p.from, p.to)),
      p.from,
      4,
    );
    const diff = now - before;
    const blocks: Block[] = [
      {
        kind: 'text',
        text: now
          ? `You've spent **${inr(now)}** on ${label} in ${p.label} across ${count} payment${count === 1 ? '' : 's'}. ${
              before ? `That's ${diff >= 0 ? 'up' : 'down'} ${pct(pctChange(now, before))} on ${p.prevLabel} (${inr(before)}).` : ''
            }`
          : `You haven't spent anything on ${label} in ${p.label}. Nice!`,
      },
    ];
    if (budget && p.from.getTime() === startOfMonth(0, ctx.now).getTime()) {
      const used = (now / budget) * 100;
      blocks.push({
        kind: 'bars',
        items: [{ label: `${label} budget`, value: `${inr(now)} of ${inr(budget)}`, pct: clamp(used), tone: used > 100 ? 'neg' : used > 80 ? 'warn' : 'pos' }],
      });
    }
    if (merchants.length) {
      blocks.push({
        kind: 'list',
        items: merchants.map((m) => ({ icon: CATEGORIES[m.category].icon, title: m.title, meta: `${m.count} payment${m.count === 1 ? '' : 's'}`, value: inr(m.total) })),
      });
    }
    return ans(
      'spending',
      blocks,
      [
        { label: 'Open analytics', icon: 'chart-pie', link: '/app/analytics', primary: true },
        { label: 'See transactions', icon: 'history', link: '/app/accounts' },
      ],
      [`How can I keep my ${label} spending low?`, 'Am I within budget?'],
    );
  }

  const total = spendIn(tx, p.from, p.to);
  const before = spendIn(tx, p.prevFrom, p.prevTo);
  const cats = categoryTotals(tx, p.from, p.to).slice(0, 5);
  const change = pctChange(total, before);
  const over = Object.entries(ctx.budgets)
    .map(([c, b]) => ({ c: c as CategoryId, b: b ?? 0, s: spendIn(tx, startOfMonth(0, ctx.now), ctx.now, c as CategoryId) }))
    .filter((x) => x.b && x.s > x.b);
  const blocks: Block[] = [
    {
      kind: 'text',
      text: `You've spent **${inr(total)}** in ${p.label}${
        before ? `, **${pct(change)} ${change <= 0 ? 'less' : 'more'}** than ${p.prevLabel} (${inr(before)})` : ''
      }.${cats[0] ? ` Your biggest category is **${CATEGORIES[cats[0].category].label}** at ${inr(cats[0].total)}.` : ''}`,
    },
  ];
  if (cats.length) {
    blocks.push({
      kind: 'bars',
      items: cats.map((c) => {
        const b = ctx.budgets[c.category];
        return {
          label: CATEGORIES[c.category].label,
          value: inr(c.total),
          pct: total ? (c.total / total) * 100 : 0,
          meta: `${pct(total ? (c.total / total) * 100 : 0)} of spend`,
          tone: (b && c.total > b ? 'neg' : 'brand') as Tone,
        };
      }),
    });
  }
  if (over.length && p.from.getTime() === startOfMonth(0, ctx.now).getTime()) {
    blocks.push({
      kind: 'note',
      tone: 'warn',
      text: `Over budget: ${over.map((o) => `${CATEGORIES[o.c].label} (+${inr(o.s - o.b)})`).join(', ')}.`,
    });
  }
  return ans(
    'spending',
    blocks,
    [
      { label: 'Open analytics', icon: 'chart-pie', link: '/app/analytics', primary: true },
      { label: 'See transactions', icon: 'history', link: '/app/accounts' },
    ],
    ['Where do I spend the most?', 'Am I within budget?', 'Give me tips to save more'],
  );
};

const spendingWhy: Handler = (q, ctx) => {
  const cat = detectCategory(q);
  if (!cat) return spending(q, ctx);
  const p = detectPeriod('', ctx.now);
  const label = CATEGORIES[cat].label;
  const now = spendIn(ctx.transactions, p.from, p.to, cat);
  const before = spendIn(ctx.transactions, p.prevFrom, p.prevTo, cat);
  const byTitle = (from: Date, to: Date) => {
    const m = new Map<string, number>();
    for (const t of ctx.transactions) if (isSpend(t) && t.category === cat && inRange(t, from, to)) m.set(t.title, (m.get(t.title) ?? 0) + t.amount);
    return m;
  };
  const a = byTitle(p.from, p.to);
  const b = byTitle(p.prevFrom, p.prevTo);
  const deltas = [...new Set([...a.keys(), ...b.keys()])]
    .map((k) => ({ k, d: (a.get(k) ?? 0) - (b.get(k) ?? 0), now: a.get(k) ?? 0 }))
    .sort((x, y) => y.d - x.d);
  const up = deltas.filter((d) => d.d > 0).slice(0, 3);
  const diff = now - before;
  const blocks: Block[] = [];
  if (diff <= 0) {
    blocks.push({ kind: 'text', text: `Good news: ${label} is actually **down ${inr(-diff)}** on ${p.prevLabel} (${inr(now)} vs ${inr(before)}).` });
  } else {
    blocks.push({
      kind: 'text',
      text: `${label} is **up ${inr(diff)}** (${pct(pctChange(now, before))}) on ${p.prevLabel}: ${inr(now)} vs ${inr(before)}.${
        up.length ? ` Most of the increase came from ${andList(up.map((u) => `**${u.k}**`))}.` : ''
      }`,
    });
    if (up.length) {
      blocks.push({
        kind: 'list',
        items: up.map((u) => ({ icon: CATEGORIES[cat].icon, title: u.k, meta: `${inr(u.now)} this month`, value: '+' + inr(u.d), tone: 'neg' as Tone })),
      });
    }
  }
  const budget = ctx.budgets[cat];
  if (budget) {
    const daysIn = new Date(ctx.now.getFullYear(), ctx.now.getMonth() + 1, 0).getDate();
    const projected = (now / Math.max(1, ctx.now.getDate())) * daysIn;
    blocks.push({
      kind: 'note',
      tone: projected > budget ? 'warn' : 'success',
      text:
        projected > budget
          ? `At this pace you'll reach about ${inr(projected)} by month end, ${inr(projected - budget)} over your ${inr(budget)} budget.`
          : `At this pace you'll finish around ${inr(projected)}, inside your ${inr(budget)} budget.`,
    });
  }
  return ans(
    'spending-why',
    blocks,
    [{ label: 'Open analytics', icon: 'chart-pie', link: '/app/analytics', primary: true }],
    [`How can I keep my ${label} spending low?`, 'Show my budgets'],
  );
};

const merchants: Handler = (q, ctx) => {
  let from = /\b(last|past) (3|three) months|\bquarter\b/.test(q) ? startOfMonth(-2, ctx.now) : startOfMonth(0, ctx.now);
  let list = topMerchants(ctx.transactions, from, 6);
  let span = from.getTime() === startOfMonth(0, ctx.now).getTime() ? `this month` : 'the last 3 months';
  if (list.length < 3) {
    from = startOfMonth(-2, ctx.now);
    list = topMerchants(ctx.transactions, from, 6);
    span = 'the last 3 months';
  }
  if (!list.length) return ans('merchants', [{ kind: 'text', text: 'I couldn’t find any card or UPI spending yet.' }]);
  const top = list[0];
  return ans(
    'merchants',
    [
      { kind: 'text', text: `Your top merchant ${span} is **${top.title}**: ${inr(top.total)} over ${top.count} payment${top.count === 1 ? '' : 's'}.` },
      {
        kind: 'list',
        items: list.map((m, i) => ({
          icon: CATEGORIES[m.category].icon,
          title: `${i + 1}. ${m.title}`,
          meta: `${CATEGORIES[m.category].label} · ${m.count} payment${m.count === 1 ? '' : 's'}`,
          value: inr(m.total),
        })),
      },
    ],
    [{ label: 'Open analytics', icon: 'chart-pie', link: '/app/analytics', primary: true }],
    ['Do I have any subscriptions?', 'How much did I spend this month?'],
  );
};

const subscriptions: Handler = (_q, ctx) => {
  const from = startOfMonth(-3, ctx.now);
  const groups = new Map<string, Transaction[]>();
  for (const t of ctx.transactions) {
    if (!isSpend(t) || new Date(t.date) < from) continue;
    const looksRecurring = /subscription|membership|recharge|broadband|sip|auto-debit/i.test(t.subtitle) || t.mode === 'Auto-debit';
    if (!looksRecurring && t.category !== 'entertainment') continue;
    groups.set(t.title, [...(groups.get(t.title) ?? []), t]);
  }
  const subs = [...groups.entries()]
    .map(([title, ts]) => {
      const months = new Set(ts.map((t) => t.date.slice(0, 7))).size;
      const latest = ts.reduce((a, b) => (a.date > b.date ? a : b));
      return { title, months, monthly: latest.amount, latest, category: latest.category };
    })
    .filter((s) => s.months >= 2 && s.category !== 'investments' && s.category !== 'rent')
    .sort((a, b) => b.monthly - a.monthly);
  if (!subs.length) return ans('subscriptions', [{ kind: 'text', text: 'I didn’t spot any recurring subscriptions in the last 3 months.' }]);
  const monthly = subs.reduce((s, x) => s + x.monthly, 0);
  return ans(
    'subscriptions',
    [
      { kind: 'text', text: `I found **${subs.length} recurring payments** costing about **${inr(monthly)} a month** (${inr(monthly * 12)} a year).` },
      {
        kind: 'list',
        items: subs.map((s) => ({
          icon: CATEGORIES[s.category].icon,
          title: s.title,
          meta: `Last charged ${date(s.latest.date)} · ${s.months} months in a row`,
          value: `${inr(s.monthly)}/mo`,
          link: `/app/accounts?txn=${s.latest.id}`,
        })),
      },
      { kind: 'note', tone: 'info', text: 'Not using one of these? Cancelling a single ₹500 plan saves ₹6,000 a year.' },
    ],
    [{ label: 'Card controls', icon: 'credit-card', link: '/app/cards' }],
    ['Give me tips to save more'],
  );
};

const income: Handler = (_q, ctx) => {
  const from = startOfMonth(0, ctx.now);
  const prevFrom = startOfMonth(-1, ctx.now);
  const inc = (a: Date, b: Date) => ctx.transactions.filter((t) => isIncome(t) && inRange(t, a, b));
  const now = inc(from, ctx.now);
  const prev = inc(prevFrom, new Date(from.getTime() - 1));
  const total = now.reduce((s, t) => s + t.amount, 0);
  const prevTotal = prev.reduce((s, t) => s + t.amount, 0);
  const spent = spendIn(ctx.transactions, from, ctx.now);
  const rate = total ? ((total - spent) / total) * 100 : 0;
  return ans(
    'income',
    [
      {
        kind: 'text',
        text: `You've received **${inr(total)}** in ${monthName(ctx.now)} so far${prevTotal ? ` (${inr(prevTotal)} in all of ${monthName(prevFrom)})` : ''}.${
          total ? ` After spending ${inr(spent)}, you've kept **${Math.max(0, Math.round(rate))}%** of it.` : ''
        }`,
      },
      ...(now.length
        ? [
            {
              kind: 'list' as const,
              items: now.slice(0, 5).map((t) => ({ icon: 'arrow-down-left', title: t.title, meta: `${t.subtitle} · ${date(t.date)}`, value: '+' + inr(t.amount), tone: 'pos' as Tone, link: `/app/accounts?txn=${t.id}` })),
            },
          ]
        : []),
    ],
    [{ label: 'Move some to a goal', icon: 'piggy-bank', link: '/app/savings', primary: true }],
    ['Which savings goal should I add money to?', 'How much did I spend this month?'],
  );
};

const budgets: Handler = (_q, ctx) => {
  const from = startOfMonth(0, ctx.now);
  const daysIn = new Date(ctx.now.getFullYear(), ctx.now.getMonth() + 1, 0).getDate();
  const rows = (Object.entries(ctx.budgets) as [CategoryId, number][])
    .filter(([, b]) => b > 0)
    .map(([c, b]) => {
      const s = spendIn(ctx.transactions, from, ctx.now, c);
      const projected = (s / Math.max(1, ctx.now.getDate())) * daysIn;
      return { c, b, s, used: (s / b) * 100, projected };
    })
    .sort((a, b) => b.used - a.used);
  if (!rows.length)
    return ans('budgets', [{ kind: 'text', text: 'You haven’t set any budgets yet. Set one per category in Analytics and I’ll track it for you.' }], [
      { label: 'Set budgets', icon: 'target', link: '/app/analytics', primary: true },
    ]);
  const over = rows.filter((r) => r.s > r.b);
  const risk = rows.filter((r) => r.s <= r.b && r.projected > r.b);
  return ans(
    'budgets',
    [
      {
        kind: 'text',
        text: `You're within budget on **${rows.length - over.length} of ${rows.length}** categories this month.${
          over.length ? ` ${over.map((o) => `**${CATEGORIES[o.c].label}**`).join(' and ')} ${over.length === 1 ? 'is' : 'are'} already over.` : ''
        }${risk.length ? ` ${CATEGORIES[risk[0].c].label} could go over at the current pace.` : ''}`,
      },
      {
        kind: 'bars',
        items: rows.map((r) => ({
          label: CATEGORIES[r.c].label,
          value: `${inr(r.s)} / ${inr(r.b)}`,
          pct: clamp(r.used),
          tone: (r.s > r.b ? 'neg' : r.projected > r.b ? 'warn' : 'pos') as Tone,
          meta: r.s > r.b ? `${inr(r.s - r.b)} over` : `${inr(r.b - r.s)} left`,
        })),
      },
    ],
    [{ label: 'Edit budgets', icon: 'target', link: '/app/analytics', primary: true }],
    over.length ? [`Why is my ${CATEGORIES[over[0].c].label} spending higher this month?`, 'Give me tips to save more'] : ['Give me tips to save more'],
  );
};

const bills: Handler = (q, ctx) => {
  const due = ctx.billers.filter((b) => b.status !== 'paid').sort((a, b) => a.dueDate.localeCompare(b.dueDate));
  if (!due.length)
    return ans(
      'bills',
      [{ kind: 'text', text: 'You’re all caught up: **no bills are due** right now. 🎉' }],
      [{ label: 'Open bills', icon: 'receipt', link: '/app/bills', primary: true }],
      ['Which of my bills can I put on AutoPay?'],
    );
  const total = due.reduce((s, b) => s + b.amountDue, 0);
  const overdue = due.filter((b) => b.status === 'overdue' || daysUntil(b.dueDate, ctx.now) < 0);
  // "Pay my electricity bill" targets that biller.
  const named = due.find((b) => q.includes(b.category) || q.includes(b.nickname.toLowerCase()) || q.includes(b.provider.toLowerCase()));
  const next = named ?? due[0];
  return ans(
    'bills',
    [
      {
        kind: 'text',
        text: `You have **${due.length} bill${due.length === 1 ? '' : 's'}** to pay, **${inr(total)}** in total. ${
          named
            ? `Your **${next.nickname}** bill from ${next.provider} is **${inr(next.amountDue)}**, ${dueLabel(next.dueDate, ctx.now)}.`
            : `The next one is **${next.nickname}** (${inr(next.amountDue)}), ${dueLabel(next.dueDate, ctx.now)}.`
        }`,
      },
      {
        kind: 'list',
        items: due.map((b) => {
          const late = b.status === 'overdue' || daysUntil(b.dueDate, ctx.now) < 0;
          return {
            icon: late ? 'circle-alert' : 'receipt',
            title: b.nickname,
            meta: `${b.provider} · ${dueLabel(b.dueDate, ctx.now)}${b.autopay ? ' · AutoPay on' : ''}`,
            value: inr(b.amountDue),
            tone: (late ? 'neg' : undefined) as Tone | undefined,
            link: `/app/bills?pay=${b.id}`,
          };
        }),
      },
      ...(overdue.length
        ? [{ kind: 'note' as const, tone: 'danger' as const, text: `${overdue.length} bill${overdue.length === 1 ? ' is' : 's are'} overdue. Paying today avoids late fees.` }]
        : []),
    ],
    [
      { label: `Pay ${next.nickname}`, icon: 'zap', link: `/app/bills?pay=${next.id}`, primary: true },
      { label: 'All bills', icon: 'receipt', link: '/app/bills' },
    ],
    ['Which of my bills can I put on AutoPay?', 'Recharge my phone'],
  );
};

const autopay: Handler = (_q, ctx) => {
  const recurring = /electricity|broadband|mobile|dth|gas|water|insurance/;
  const on = ctx.billers.filter((b) => b.autopay);
  const candidates = ctx.billers.filter((b) => !b.autopay && recurring.test(b.category));
  return ans(
    'autopay',
    [
      {
        kind: 'text',
        text: candidates.length
          ? `**${candidates.length} bill${candidates.length === 1 ? ' is a' : 's are'} good fit${candidates.length === 1 ? '' : 's'} for AutoPay**: they come every month, so you'll never pay late.${
              on.length ? ` ${on.length} already ${on.length === 1 ? 'has' : 'have'} it on.` : ''
            }`
          : 'All your regular bills already have AutoPay on. Nice!',
      },
      ...(candidates.length
        ? [
            {
              kind: 'list' as const,
              items: candidates.map((b) => ({ icon: 'calendar-clock', title: b.nickname, meta: `${b.provider} · usually about ${inr(b.amountDue || 0)}`, value: 'Off', link: '/app/bills' })),
            },
            {
              kind: 'steps' as const,
              items: ['Open **Bill Payments**.', 'Find the biller in **Saved billers**.', 'Switch **AutoPay** on. We’ll pay on the due date and notify you first.'],
            },
          ]
        : []),
    ],
    [{ label: 'Manage AutoPay', icon: 'repeat', link: '/app/bills', primary: true }],
    ['Which bills are due?'],
  );
};

const creditCard: Handler = (_q, ctx) => {
  const card = ctx.cards.find((c) => c.kind === 'credit');
  if (!card) return ans('credit-card', [{ kind: 'text', text: 'You don’t have a NexaBank credit card yet.' }], [{ label: 'Cards', icon: 'credit-card', link: '/app/cards' }]);
  const used = card.limit ? (card.used / card.limit) * 100 : 0;
  const points = card.rewardPoints ?? 0;
  const blocks: Block[] = [
    {
      kind: 'text',
      text: `Your **${card.name}** (${last4(card.last4)}) has **${inr(card.used)}** outstanding${
        card.dueDate ? `, ${dueLabel(card.dueDate, ctx.now)} on ${date(card.dueDate)}` : ''
      }.${card.minDue ? ` The minimum due is ${inr(card.minDue)}, but paying in full avoids interest.` : ''}`,
    },
    { kind: 'bars', items: [{ label: 'Credit used', value: `${inr(card.used)} of ${inr(card.limit)}`, pct: clamp(used), tone: used > 30 ? 'warn' : 'pos', meta: `${pct(used)} used` }] },
    {
      kind: 'stats',
      items: [
        { label: 'Available', value: inr(card.limit - card.used), tone: 'pos' },
        { label: 'Reward points', value: points.toLocaleString('en-IN') },
        { label: 'Points value', value: inr(points * 0.25) },
      ],
    },
  ];
  if (card.frozen) blocks.push({ kind: 'note', tone: 'warn', text: 'This card is frozen, so new payments will be declined until you unfreeze it.' });
  else if (used > 30) blocks.push({ kind: 'note', tone: 'info', text: 'Keeping usage under 30% of your limit helps your credit score.' });
  return ans(
    'credit-card',
    blocks,
    [
      { label: 'Pay card bill', icon: 'indian-rupee', link: '/app/cards?pay=1', primary: true },
      { label: 'Open cards', icon: 'credit-card', link: `/app/cards?card=${card.id}` },
    ],
    ['How do I freeze my card?', 'Where do I spend the most?'],
  );
};

const goals: Handler = (q, ctx) => {
  if (!ctx.goals.length)
    return ans('goals', [{ kind: 'text', text: 'You don’t have any savings goals yet. Create one and I’ll work out the monthly amount for you.' }], [
      { label: 'Create a goal', icon: 'target', link: '/app/savings?new=1', primary: true },
    ]);
  const rows = ctx.goals.map((g) => ({ g, ...goalStatus(g, ctx.now) }));
  const behind = rows.filter((r) => r.state === 'behind' || r.state === 'overdue').sort((a, b) => a.months - b.months);
  const pick = behind[0] ?? rows.filter((r) => r.state !== 'done').sort((a, b) => a.months - b.months)[0];
  const asking = /\b(which|what|where|should)\b.*\b(add|put|move|top)\b|\badd money to\b/.test(q);
  const saved = ctx.goals.reduce((s, g) => s + g.saved, 0);
  const target = ctx.goals.reduce((s, g) => s + g.target, 0);
  const blocks: Block[] = [];
  if (asking && pick) {
    blocks.push({
      kind: 'text',
      text:
        pick.state === 'behind' || pick.state === 'overdue'
          ? `I'd top up **${pick.g.name}** first. It's due by ${dateY(pick.g.targetDate)} and needs about **${inr(pick.needed)}/month**, more than your ${inr(pick.g.monthly)} plan.`
          : `Everything is on track. **${pick.g.name}** has the nearest date (${dateY(pick.g.targetDate)}), so extra money there finishes it soonest.`,
    });
  } else {
    blocks.push({
      kind: 'text',
      text: `You've saved **${inr(saved)}** of ${inr(target)} across ${ctx.goals.length} goals. ${
        behind.length ? `${behind.length} need${behind.length === 1 ? 's' : ''} a boost.` : 'All of them are on track.'
      }`,
    });
  }
  blocks.push({
    kind: 'bars',
    items: rows.map((r) => ({
      label: r.g.name,
      value: `${inrc(r.g.saved)} / ${inrc(r.g.target)}`,
      pct: clamp(r.pct),
      tone: (r.state === 'done' || r.state === 'on-track' ? 'pos' : 'warn') as Tone,
      meta: r.state === 'done' ? 'Goal reached' : r.state === 'on-track' ? `On track · by ${date(r.g.targetDate)}` : `Needs ${inr(r.needed)}/mo`,
    })),
  });
  return ans(
    'goals',
    blocks,
    [
      pick ? { label: `Add to ${pick.g.name}`, icon: 'plus', link: `/app/savings?goal=${pick.g.id}`, primary: true } : { label: 'Savings', icon: 'piggy-bank', link: '/app/savings', primary: true },
      { label: 'New goal', icon: 'target', link: '/app/savings?new=1' },
    ],
    ['When does my FD mature?', 'Give me tips to save more'],
  );
};

const fd: Handler = (_q, ctx) => {
  const fds = ctx.accounts.filter((a) => a.type === 'fixed-deposit');
  if (!fds.length) return howtoFd('', ctx);
  const blocks: Block[] = [];
  const first = [...fds].sort((a, b) => (a.maturityDate ?? '').localeCompare(b.maturityDate ?? ''))[0];
  const days = first.maturityDate ? daysUntil(first.maturityDate, ctx.now) : 0;
  blocks.push({
    kind: 'text',
    text: `Your **${inr(first.balance)}** fixed deposit at **${first.interestRate}% p.a.** matures on **${first.maturityDate ? dateY(first.maturityDate) : '—'}**${
      days > 0 ? ` (in ${days} days)` : ''
    }. You'll get **${inr(first.maturityAmount ?? first.balance)}**, which is ${inr((first.maturityAmount ?? first.balance) - first.balance)} in interest.`,
  });
  const opened = new Date(first.openedOn).getTime();
  const end = first.maturityDate ? new Date(first.maturityDate).getTime() : opened;
  const progress = end > opened ? ((ctx.now.getTime() - opened) / (end - opened)) * 100 : 100;
  blocks.push({ kind: 'bars', items: [{ label: 'Term completed', value: pct(progress), pct: clamp(progress), tone: 'brand', meta: `Opened ${dateY(first.openedOn)}` }] });
  if (fds.length > 1)
    blocks.push({
      kind: 'list',
      items: fds.map((a) => ({ icon: 'vault', title: `${inr(a.balance)} · ${a.interestRate}%`, meta: `Matures ${a.maturityDate ? dateY(a.maturityDate) : '—'}`, value: inr(a.maturityAmount ?? a.balance), link: `/app/accounts?account=${a.id}` })),
    });
  blocks.push({ kind: 'note', tone: 'info', text: 'Breaking an FD early costs 1% off the rate. If you need cash, a loan against your FD is usually cheaper.' });
  return ans(
    'fd',
    blocks,
    [
      { label: 'View deposit', icon: 'vault', link: `/app/accounts?account=${first.id}`, primary: true },
      { label: 'Open a new FD', icon: 'plus', link: '/app/savings?fd=1' },
    ],
    ['How do I open an FD?', 'How are my savings goals doing?'],
  );
};

const transactions: Handler = (q, ctx) => {
  const words = q
    .replace(/[^a-z0-9\s]/g, ' ')
    .split(/\s+/)
    .filter((w) => w.length > 2 && !STOP.has(w));
  // Payee nicknames ("mom", "landlord") resolve to the payee's name.
  const payee = ctx.payees.find((p) => words.some((w) => p.name.toLowerCase().split(' ').includes(w) || p.nickname?.toLowerCase() === w));
  const terms = payee ? [payee.name.toLowerCase()] : words;
  const sorted = [...ctx.transactions].sort((a, b) => b.date.localeCompare(a.date));
  const matches = terms.length
    ? sorted.filter((t) => terms.some((w) => t.title.toLowerCase().includes(w) || (!payee && t.subtitle.toLowerCase().includes(w))))
    : [];

  if (terms.length && matches.length) {
    const lastT = matches[0];
    const since = new Date(ctx.now.getTime() - 90 * DAY);
    const recent = matches.filter((t) => new Date(t.date) >= since);
    const out = recent.filter((t) => t.type === 'debit').reduce((s, t) => s + t.amount, 0);
    const name = payee?.name ?? lastT.title;
    return ans(
      'transactions',
      [
        {
          kind: 'text',
          text: `Your last ${lastT.type === 'credit' ? 'payment from' : 'payment to'} **${name}** was **${inr(lastT.amount)}** on ${dateY(lastT.date)} via ${lastT.mode}.${
            recent.length > 1 ? ` In the last 90 days: ${recent.length} payments${out ? `, ${inr(out)} sent` : ''}.` : ''
          }`,
        },
        {
          kind: 'list',
          items: matches.slice(0, 5).map((t) => ({
            icon: t.type === 'credit' ? 'arrow-down-left' : CATEGORIES[t.category].icon,
            title: t.title,
            meta: `${date(t.date)} · ${t.mode}${t.status !== 'success' ? ` · ${t.status}` : ''}`,
            value: (t.type === 'credit' ? '+' : '−') + inr(t.amount),
            tone: (t.type === 'credit' ? 'pos' : undefined) as Tone | undefined,
            link: `/app/accounts?txn=${t.id}`,
          })),
        },
      ],
      [
        ...(payee ? [{ label: `Pay ${payee.name.split(' ')[0]} again`, icon: 'repeat', link: `/app/transfers?payee=${payee.id}&amount=${lastT.amount}`, primary: true }] : []),
        { label: 'View details', icon: 'file-text', link: `/app/accounts?txn=${lastT.id}`, primary: !payee },
      ],
      ['Show my recent transactions'],
    );
  }

  // A saved payee paid before this statement period: use the payee record.
  if (payee) {
    const first = payee.name.split(' ')[0];
    return ans(
      'transactions',
      [
        {
          kind: 'text',
          text: payee.lastPaid
            ? `You last paid **${payee.name}**${payee.nickname ? ` (${payee.nickname})` : ''} on **${dateY(payee.lastPaid)}**, ${daysUntil(payee.lastPaid, ctx.now) <= -1 ? `${-daysUntil(payee.lastPaid, ctx.now)} days ago` : 'today'}. Want to send money again? I'll fill in their details.`
            : `You haven't paid **${payee.name}** yet. They're saved as a payee, so you can send money in a few taps.`,
        },
        {
          kind: 'list',
          items: [{ icon: 'user-round', title: payee.name, meta: `${payee.bank} · ${last4(payee.accountNumber)}${payee.upiId ? ` · ${payee.upiId}` : ''}`, link: `/app/transfers?payee=${payee.id}` }],
        },
      ],
      [
        { label: `Pay ${first}`, icon: 'send', link: `/app/transfers?payee=${payee.id}`, primary: true },
        ...(payee.upiId ? [{ label: 'Pay via UPI', icon: 'scan-line', link: `/app/upi?to=${encodeURIComponent(payee.upiId)}` }] : []),
      ],
      ['Show my recent transactions'],
    );
  }

  // Not a merchant or payee: maybe it's a help topic ("international transactions").
  if (terms.length) {
    const h = helpArticle(q);
    if (h) return h;
  }

  if (terms.length && /\b(find|search|did i|when did|last (paid|payment)|payment to|paid)\b/.test(q)) {
    return ans(
      'transactions',
      [{ kind: 'text', text: `I couldn't find any transactions matching **“${terms.join(' ')}”**. Try a merchant or payee name, like “Swiggy” or “Priya”.` }],
      [{ label: 'Search all transactions', icon: 'search', link: '/app/accounts' }],
      ['Show my recent transactions'],
    );
  }

  const recent = sorted.slice(0, 6);
  return ans(
    'transactions',
    [
      { kind: 'text', text: `Here are your **${recent.length} latest transactions**. Tap one for full details and the receipt.` },
      {
        kind: 'list',
        items: recent.map((t) => ({
          icon: t.type === 'credit' ? 'arrow-down-left' : CATEGORIES[t.category].icon,
          title: t.title,
          meta: `${t.subtitle} · ${date(t.date)}`,
          value: (t.type === 'credit' ? '+' : '−') + inr(t.amount),
          tone: (t.type === 'credit' ? 'pos' : undefined) as Tone | undefined,
          link: `/app/accounts?txn=${t.id}`,
        })),
      },
    ],
    [
      { label: 'All transactions', icon: 'history', link: '/app/accounts', primary: true },
      { label: 'Download statement', icon: 'file-down', link: '/app/accounts' },
    ],
    ['When did I last pay Priya?', 'Where do I spend the most?'],
  );
};

function parseAmount(q: string): number | null {
  const m = q.match(/(?:₹|rs\.?|inr)?\s*(\d[\d,]*(?:\.\d+)?)\s*(k|thousand|l|lakh|lakhs)?\b/);
  if (!m) return null;
  let n = parseFloat(m[1].replace(/,/g, ''));
  if (m[2] === 'k' || m[2] === 'thousand') n *= 1000;
  if (m[2] === 'l' || m[2] === 'lakh' || m[2] === 'lakhs') n *= 100000;
  return n > 0 ? Math.round(n) : null;
}

const paySomeone: Handler = (q, ctx) => {
  const amount = parseAmount(q);
  const words = q.replace(/[^a-z0-9\s]/g, ' ').split(/\s+/);
  const payee = ctx.payees.find((p) => words.some((w) => w.length > 2 && (p.name.toLowerCase().split(' ').includes(w) || p.nickname?.toLowerCase() === w)));
  const contact = payee ? undefined : ctx.upiContacts.find((c) => words.some((w) => w.length > 2 && c.name.toLowerCase().split(' ').includes(w)));
  const amt = amount ? inr(amount) : 'money';
  if (payee) {
    return ans(
      'pay-someone',
      [
        {
          kind: 'text',
          text: `Ready to send **${amt}** to **${payee.name}**${payee.nickname ? ` (${payee.nickname})` : ''}, ${payee.bank} ${last4(payee.accountNumber)}. I've filled in the details. You'll review them and confirm with your PIN.`,
        },
        { kind: 'note', tone: 'info', text: 'I never move money on my own. Nothing is sent until you confirm.' },
      ],
      [
        { label: 'Review transfer', icon: 'send', link: `/app/transfers?payee=${payee.id}${amount ? `&amount=${amount}` : ''}`, primary: true },
        ...(payee.upiId ? [{ label: 'Pay via UPI', icon: 'scan-line', link: `/app/upi?to=${encodeURIComponent(payee.upiId)}` }] : []),
      ],
      [`When did I last pay ${payee.name.split(' ')[0]}?`],
    );
  }
  if (contact) {
    return ans(
      'pay-someone',
      [{ kind: 'text', text: `**${contact.name}** is in your UPI contacts (${contact.upiId}). I'll open UPI with them selected; enter ${amount ? `${amt}` : 'the amount'} and confirm with your UPI PIN.` }],
      [{ label: `Pay ${contact.name.split(' ')[0]} on UPI`, icon: 'scan-line', link: `/app/upi?to=${encodeURIComponent(contact.upiId)}`, primary: true }],
    );
  }
  return ans(
    'pay-someone',
    [
      { kind: 'text', text: `I couldn't find that person in your payees or UPI contacts. You can pay any UPI ID, or add them as a payee with their account number and IFSC.` },
    ],
    [
      { label: 'Add a payee', icon: 'user-plus', link: '/app/transfers', primary: true },
      { label: 'Pay a UPI ID', icon: 'scan-line', link: '/app/upi' },
    ],
    ['How do I add a payee?'],
  );
};

const recharge: Handler = (_q, ctx) => {
  // Bills fills in your own number only when it has all 10 digits (http mode sends it masked).
  const phone = ctx.profile?.phone ?? '';
  const own = /^[6-9]\d{9}$/.test(phone.replace(/\D/g, '').slice(-10));
  return ans(
    'recharge',
    [
      {
        kind: 'text',
        text: own
          ? `I'll open mobile recharge with **${phone}** filled in. Pick a plan and pay from any account.`
          : `I'll open mobile recharge. Enter the number, pick a plan and pay from any account.`,
      },
    ],
    [{ label: 'Recharge now', icon: 'smartphone', link: '/app/bills?recharge=1', primary: true }],
    ['Which bills are due?'],
  );
};

const howtoTransfer: Handler = () =>
  ans(
    'howto-transfer',
    [
      { kind: 'text', text: 'Sending money to any bank account takes about a minute:' },
      {
        kind: 'steps',
        items: [
          'Open **Transfers** and pick a saved payee, or add a new one.',
          'Enter the amount. Choose **IMPS** for instant, **NEFT** for half-hourly batches, or **RTGS** for ₹2 lakh and above.',
          'Review the details: name, account, amount and charges (always ₹0 on NexaBank).',
          'Confirm with your **4-digit PIN**.',
          'Download the receipt or view it in your account.',
        ],
      },
      {
        kind: 'stats',
        items: [
          { label: 'IMPS', value: 'Instant · up to ₹5L' },
          { label: 'NEFT', value: '30 min · no limit' },
          { label: 'RTGS', value: 'Real time · ₹2L+' },
        ],
      },
    ],
    [
      { label: 'Start a transfer', icon: 'send', link: '/app/transfers', primary: true },
      { label: 'IMPS vs NEFT', icon: 'book-open', link: '/app/help?article=neft-imps' },
    ],
    ['How do I add a payee?', 'Send ₹2,000 to Priya'],
  );

const howtoUpi: Handler = (_q, ctx) =>
  ans(
    'howto-upi',
    [
      { kind: 'text', text: `Your UPI ID is **${ctx.profile?.upiId ?? 'shown on the UPI page'}**. Share it or your QR code to get paid. To pay someone:` },
      {
        kind: 'steps',
        items: [
          'Open **UPI** and pick a contact, enter a UPI ID, or tap **Scan QR**.',
          'Enter the amount and an optional note.',
          'Confirm with your **UPI PIN**. Payments under ₹500 can use UPI Lite without a PIN.',
        ],
      },
      { kind: 'note', tone: 'warn', text: 'You never need your PIN to **receive** money. If someone asks you to enter it to “collect” a payment, it’s a scam.' },
    ],
    [
      { label: 'Open UPI', icon: 'scan-line', link: '/app/upi', primary: true },
      { label: 'Scan a QR', icon: 'qr-code', link: '/app/upi?scan=1' },
    ],
    ['What’s my UPI limit?', 'Show my recent transactions'],
  );

const howtoPayee: Handler = () =>
  ans(
    'howto-payee',
    [
      { kind: 'text', text: 'To add someone you can transfer to:' },
      {
        kind: 'steps',
        items: [
          'Open **Transfers** and tap **Add payee**.',
          'Enter their name and account number twice (pasting is blocked to avoid mistakes).',
          'Enter the **IFSC**. We check it and show the bank and branch.',
          'Save. You can send money straight away.',
        ],
      },
      { kind: 'note', tone: 'info', text: 'For your safety, a new payee can receive up to ₹50,000 in the first 24 hours.' },
    ],
    [{ label: 'Add a payee', icon: 'user-plus', link: '/app/transfers', primary: true }],
    ['How do I send money?'],
  );

const howtoFd: Handler = () =>
  ans(
    'howto-fd',
    [
      { kind: 'text', text: 'You can open a fixed deposit in under a minute, from ₹10,000:' },
      {
        kind: 'steps',
        items: [
          'Go to **Savings & Goals** and tap **Open FD**.',
          'Choose the amount and tenure. The calculator shows your maturity amount.',
          'Pick the account to pay from, review and confirm.',
        ],
      },
      {
        kind: 'stats',
        items: [
          { label: '6–11 months', value: '6.5%' },
          { label: '444 days', value: '7.25%', tone: 'pos' },
          { label: '2–3 years', value: '7.1%' },
        ],
      },
      { kind: 'note', tone: 'info', text: 'Senior citizens earn an extra 0.5% p.a. Interest is compounded quarterly.' },
    ],
    [
      { label: 'Open an FD', icon: 'vault', link: '/app/savings?fd=1', primary: true },
      { label: 'About FDs', icon: 'book-open', link: '/app/help?article=fd' },
    ],
    ['When does my FD mature?'],
  );

const howtoStatement: Handler = () =>
  ans(
    'howto-statement',
    [
      { kind: 'text', text: 'To download a statement:' },
      {
        kind: 'steps',
        items: ['Open **Accounts** and pick the account.', 'Tap **Statement**.', 'Choose this month, last month, 3 or 6 months, then **Download CSV**.'],
      },
    ],
    [
      { label: 'Go to Accounts', icon: 'file-down', link: '/app/accounts', primary: true },
      { label: 'Statement help', icon: 'book-open', link: '/app/help?article=statement' },
    ],
  );

const freezeCard: Handler = (q, ctx) => {
  const lost = /\b(lost|stolen|missing|theft)\b/.test(q);
  const card = ctx.cards.find((c) => c.kind === 'credit') ?? ctx.cards[0];
  const frozen = ctx.cards.filter((c) => c.frozen);
  return ans(
    'freeze-card',
    [
      {
        kind: 'text',
        text: lost
          ? 'Sorry to hear that. **Freeze the card right now**. It takes one tap and stops every new payment. If you can’t find it, block it and we’ll send a replacement.'
          : 'Freezing pauses all new payments on a card instantly. You can unfreeze it any time, so it’s perfect when you’ve misplaced it.',
      },
      {
        kind: 'steps',
        items: ['Open **Cards** and pick the card.', 'Tap **Freeze** and confirm.', lost ? 'Then tap **Block card** to cancel it for good and get a replacement.' : 'Tap **Unfreeze** when you find it.'],
      },
      ...(frozen.length ? [{ kind: 'note' as const, tone: 'info' as const, text: `Already frozen: ${frozen.map((c) => `${c.name} ${last4(c.last4)}`).join(', ')}.` }] : []),
    ],
    [
      { label: 'Freeze card now', icon: 'snowflake', link: `/app/cards?${card ? `card=${card.id}&` : ''}freeze=1`, primary: true },
      { label: 'Freezing help', icon: 'book-open', link: '/app/help?article=freeze-card' },
    ],
    ['I see a payment I don’t recognise'],
  );
};

const tips: Handler = (q, ctx) => {
  const cat = detectCategory(q);
  const from = startOfMonth(0, ctx.now);
  const tx = ctx.transactions;
  const out: Block[] = [];
  const items: { icon: string; title: string; meta: string; link?: string }[] = [];

  if (cat) {
    const label = CATEGORIES[cat].label;
    const spent = spendIn(tx, from, ctx.now, cat);
    const count = tx.filter((t) => isSpend(t) && t.category === cat && inRange(t, from, ctx.now)).length;
    out.push({ kind: 'text', text: `You've spent **${inr(spent)}** on ${label} this month over ${count} payments. A few ideas to keep it low:` });
    const byCat: Partial<Record<CategoryId, string[]>> = {
      food: ['Cook in bulk twice a week; delivery fees and surge charges add up fast.', 'Set a weekly delivery cap, say 2 orders.', 'Use the restaurant’s own offers instead of app discounts with minimum orders.'],
      groceries: ['Plan meals for the week and shop from a list.', 'Buy staples monthly in bulk; quick-commerce prices are often higher.', 'Check unit prices, not pack prices.'],
      shopping: ['Wait 48 hours before any non-essential buy over ₹2,000.', 'Unsubscribe from sale emails and app notifications.', 'Move the money you didn’t spend straight into a goal.'],
      travel: ['Use the metro or a monthly pass for regular commutes.', 'Book trains and flights 3–4 weeks ahead.', 'Share rides for airport trips.'],
      entertainment: ['Rotate streaming apps: keep one at a time.', 'Use annual plans for the ones you keep; they’re cheaper per month.', 'Check for free plans bundled with your mobile or broadband.'],
      health: ['Use generic medicines where your doctor allows.', 'Annual gym plans cost less per month than monthly ones, if you’ll really go.'],
      fuel: ['Keep tyres inflated; it saves up to 3% on fuel.', 'Combine errands into one trip.'],
    };
    (byCat[cat] ?? ['Set a budget for it in Analytics and I’ll warn you before you go over.']).forEach((t) => items.push({ icon: 'lightbulb', title: t, meta: label }));
    const b = ctx.budgets[cat];
    if (b) items.push({ icon: 'target', title: `Your budget is ${inr(b)}; you have ${inr(Math.max(0, b - spent))} left this month.`, meta: 'Budget', link: '/app/analytics' });
  } else {
    out.push({ kind: 'text', text: 'Here are a few ideas based on your own spending:' });
    const cats = categoryTotals(tx, from, ctx.now);
    const over = cats.find((c) => (ctx.budgets[c.category] ?? Infinity) < c.total);
    if (over) items.push({ icon: 'target', title: `${CATEGORIES[over.category].label} is ${inr(over.total - (ctx.budgets[over.category] ?? 0))} over budget. Pause it for the rest of the month.`, meta: 'Budget', link: '/app/analytics' });
    const delivery = tx.filter((t) => isSpend(t) && t.category === 'food' && inRange(t, from, ctx.now));
    if (delivery.length >= 4)
      items.push({ icon: 'utensils', title: `${delivery.length} Food & Dining payments this month (${inr(delivery.reduce((s, t) => s + t.amount, 0))}). Halving them saves about ${inr(delivery.reduce((s, t) => s + t.amount, 0) / 2)}.`, meta: 'Food & Dining' });
    const primary = ctx.accounts.find((a) => a.primary) ?? ctx.accounts[0];
    const monthSpend = spendIn(tx, startOfMonth(-1, ctx.now), new Date(from.getTime() - 1));
    const idle = primary ? primary.balance - Math.max(monthSpend * 1.5, 50000) : 0;
    if (idle > 50000)
      items.push({
        icon: 'vault',
        title: `About ${inr(idle)} is sitting idle in ${primary.name}. In a 444-day FD at 7.25% it would earn roughly ${inr(idle * 0.0725 * (444 / 365))}.`,
        meta: 'Fixed deposit',
        link: '/app/savings?fd=1',
      });
    items.push({ icon: 'piggy-bank', title: 'Turn on round-ups: every card and UPI payment rounds up to the nearest ₹10 and the change goes to a goal.', meta: 'Auto-save', link: '/app/savings' });
    const card = ctx.cards.find((c) => c.kind === 'credit');
    if (card && card.limit && card.used / card.limit > 0.3) items.push({ icon: 'credit-card', title: `Your card is ${pct((card.used / card.limit) * 100)} used. Pay it down below 30% to help your credit score.`, meta: 'Credit card', link: '/app/cards?pay=1' });
    items.push({ icon: 'repeat', title: 'Review subscriptions every quarter and cancel the ones you no longer use.', meta: 'Subscriptions' });
  }
  out.push({ kind: 'list', items: items.slice(0, 5) });
  return ans(
    'tips',
    out,
    [
      { label: 'Set up round-ups', icon: 'piggy-bank', link: '/app/savings', primary: true },
      { label: 'Budgets', icon: 'target', link: '/app/analytics' },
    ],
    ['Do I have any subscriptions?', 'Am I within budget?'],
  );
};

const security: Handler = (q, ctx) => {
  const unknown = /\b(don'?t recogni[sz]e|didn'?t make|unknown|unauthori[sz]ed|suspicious|not me|wasn'?t me|fraud)\b/.test(q);
  const card = ctx.cards.find((c) => c.kind === 'credit') ?? ctx.cards[0];
  return ans(
    'security',
    [
      {
        kind: 'text',
        text: unknown
          ? 'Let’s secure your account right away. Act quickly; the sooner you report, the better the chance of getting money back.'
          : 'NexaBank will **never** ask for your OTP, PIN, CVV or password by phone, SMS or email. Anyone who does is a fraudster.',
      },
      {
        kind: 'steps',
        items: unknown
          ? [
              '**Freeze your card** so no new payments go through.',
              'Check **recent transactions** and note the ones you don’t recognise.',
              'Report it from the **Help Center** (Report fraud).',
              'In India you can also call the national cyber-crime helpline **1930** or file at cybercrime.gov.in.',
              'Change your PIN and log out of devices you don’t know (Settings → Security).',
            ]
          : [
              'Never share an OTP, even with someone claiming to be from the bank.',
              'You never need your UPI PIN to **receive** money.',
              'Don’t install screen-sharing apps at someone’s request.',
              'Turn on login alerts and review logged-in devices in Settings.',
            ],
      },
    ],
    [
      { label: unknown ? 'Freeze card now' : 'Security settings', icon: unknown ? 'snowflake' : 'shield-check', link: unknown ? `/app/cards?${card ? `card=${card.id}&` : ''}freeze=1` : '/app/settings', primary: true },
      ...(unknown ? [{ label: 'Recent transactions', icon: 'history', ask: 'Show my recent transactions' }] : []),
      { label: 'OTP safety', icon: 'book-open', link: '/app/help?article=otp-safety' },
    ],
    unknown ? ['How do I freeze my card?'] : ['I see a payment I don’t recognise'],
  );
};

function helpArticle(q: string): NexaAnswer | null {
  const words = q.replace(/[^a-z0-9\s]/g, ' ').split(/\s+/).filter((w) => w.length > 2 && !STOP.has(w));
  if (!words.length) return null;
  let best: { a: (typeof HELP_ARTICLES)[number]; score: number } | null = null;
  for (const a of HELP_ARTICLES) {
    const hay = (a.q + ' ' + a.tags.join(' ')).toLowerCase();
    const score = words.reduce((s, w) => s + (a.tags.includes(w) ? 2 : hay.includes(w) ? 1 : 0), 0);
    if (score >= 2 && (!best || score > best.score)) best = { a, score };
  }
  if (!best) return null;
  const a = best.a;
  return ans(
    'help-article',
    [
      { kind: 'text', text: `**${a.q}**` },
      { kind: 'text', text: a.a },
    ],
    [
      ...(a.link ? [{ label: a.link.label, icon: 'arrow-right', link: a.link.url, primary: true }] : []),
      { label: 'Read in Help Center', icon: 'book-open', link: `/app/help?article=${a.id}`, primary: !a.link },
    ],
    ['What else can you do?'],
  );
}

const fallback: Handler = (q) =>
  helpArticle(q) ??
  ans(
    'fallback',
    [
      { kind: 'text', text: 'I’m not sure I understood that. I’m a demo assistant, so I’m best with questions about **your balances, spending, bills, cards, goals and how to use NexaBank**.' },
      { kind: 'text', text: 'Try one of these:' },
    ],
    [{ label: 'Browse Help Center', icon: 'life-buoy', link: '/app/help' }],
    ['What’s my balance?', 'Which bills are due?', 'How do I use UPI?', 'Give me tips to save more'],
  );

// ───────────────────────── router ─────────────────────────

const has = (q: string, re: RegExp) => re.test(q);

/** Pick the intent for a question and build the answer from live data. */
export function answer(raw: string, ctx: NexaContext): NexaAnswer {
  const q = raw
    .toLowerCase()
    .replace(/[’‘]/g, "'")
    .replace(/&/g, ' and ')
    .replace(/\s+/g, ' ')
    .trim();
  const short = q.split(' ').length <= 4;
  const howto = has(q, /\b(how (do|can|to|should)|steps|guide|walk me|teach me|way to|help me)\b/);

  if (!q) return fallback(q, ctx);
  if (short && has(q, /^(hi|hii+|hello|hey|hola|namaste|yo|good (morning|afternoon|evening))\b/)) return greeting(q, ctx);
  if (short && has(q, /^(thanks|thank you|thx|ty|great|awesome|cool|perfect|nice|ok(ay)?)\b/)) return thanks(q, ctx);
  if (has(q, /\b(what can you do|who are you|what are you|help me with|what do you know|capabilit)/)) return capabilities(q, ctx);

  // Safety first.
  if (has(q, /\b(freeze|unfreeze|block|lost|stolen|missing)\b/) && has(q, /\bcards?\b/)) return freezeCard(q, ctx);
  if (has(q, /\b(fraud|scam|phish|hack|otp|suspicious|unauthori[sz]ed|don'?t recogni[sz]e|didn'?t make|not me|wasn'?t me|unknown (payment|transaction|debit)|is it safe|security)\b/))
    return security(q, ctx);

  // Actions.
  if (has(q, /\b(recharge|top ?up my (phone|mobile)|prepaid)\b/)) return recharge(q, ctx);
  if (!howto && has(q, /^(please )?(send|transfer|pay)\b/) && !has(q, /\b(bills?|card bill|credit card)\b/)) return paySomeone(q, ctx);

  // How-tos.
  if (howto || has(q, /\b(how)\b/)) {
    if (has(q, /\bpayee\b/)) return howtoPayee(q, ctx);
    if (has(q, /\b(upi|qr|scan)\b/)) return howtoUpi(q, ctx);
    if (has(q, /\b(fd|fixed deposit)\b/) && has(q, /\b(open|start|create|new|book|make)\b/)) return howtoFd(q, ctx);
    if (has(q, /\bstatement\b/)) return howtoStatement(q, ctx);
    if (has(q, /\b(transfer|send money|neft|imps|rtgs|bank account)\b/)) return howtoTransfer(q, ctx);
  }
  if (has(q, /\b(open|start|book|create) (an? |new )?(fd|fixed deposit)\b/)) return howtoFd(q, ctx);
  if (has(q, /\bupi id\b/)) return howtoUpi(q, ctx);

  // Specific help topics.
  if ((has(q, /\bupi\b/) && has(q, /\blimits?\b/)) || has(q, /\bhide\b/) || (has(q, /\b(pin|password)\b/) && has(q, /\b(change|reset|forgot|update)\b/))) {
    const h = helpArticle(q);
    if (h) return h;
  }

  // Money insights.
  if (has(q, /\bauto ?-?pay\b/)) return autopay(q, ctx);
  if (has(q, /\bwhy\b/) && has(q, /\b(spend|spent|spending|higher|more|increase|up)\b/)) return spendingWhy(q, ctx);
  if (has(q, /\b(tips?|save more|saving tips|cut (back|down)|reduce|keep .* low|lower my|spend less|how can i save|advice)\b/)) return tips(q, ctx);
  if (has(q, /\bbudgets?\b/)) return budgets(q, ctx);
  if (has(q, /\b(subscriptions?|recurring|memberships?)\b/)) return subscriptions(q, ctx);
  if (has(q, /\b(merchants?|where do i (spend|shop)|spend the most|top (shops|stores|places|brands)|most money on)\b/)) return merchants(q, ctx);
  if (has(q, /\b(spend|spent|spending|expenses?|outgoings?|where did my money|where does my money|breakdown|categor(y|ies))\b/)) return spending(q, ctx);
  if (has(q, /\b(salary|income|earn(ed|ings)?|credited|received)\b/)) return income(q, ctx);
  if (has(q, /\b(credit card|card bill|card due|card limit|rewards?|points|utili[sz]ation|card usage|cards?)\b/)) return creditCard(q, ctx);
  if (has(q, /\b(bills?|due|overdue|electricity|broadband|dth|gas|water|fastag|premium)\b/)) return bills(q, ctx);
  if (has(q, /\b(goals?|saving for|savings progress)\b/)) return goals(q, ctx);
  if (has(q, /\b(fd|fds|fixed deposits?|matur(e|es|ity)|deposit)\b/)) return fd(q, ctx);
  if (has(q, /\b(balance|how much (money|do i have|cash)|net worth|my accounts?|total money|savings account|salary account)\b/)) return balance(q, ctx);
  if (has(q, /\b(transactions?|recent|history|did i pay|when did i|last paid|payment to|paid|find|search)\b/)) return transactions(q, ctx);
  if (has(q, /\bupi\b/)) return howtoUpi(q, ctx);
  if (has(q, /\b(transfer|neft|imps|rtgs)\b/)) return howtoTransfer(q, ctx);

  // A payee or merchant name on its own ("Priya", "Swiggy").
  const t = transactions(q, ctx);
  if (t.blocks[0]?.kind === 'text' && t.blocks.length > 1 && /^Your last/.test(t.blocks[0].text)) return t;

  return fallback(q, ctx);
}

/** Plain text of an answer, for copying. */
export function answerText(a: NexaAnswer): string {
  const strip = (s: string) => s.replace(/\*\*/g, '');
  return a.blocks
    .map((b) => {
      switch (b.kind) {
        case 'text':
          return strip(b.text);
        case 'note':
          return strip(b.text);
        case 'stats':
          return b.items.map((i) => `${i.label}: ${i.value}`).join('\n');
        case 'bars':
          return b.items.map((i) => `${i.label}: ${i.value}${i.meta ? ` (${i.meta})` : ''}`).join('\n');
        case 'list':
          return b.items.map((i) => `• ${i.title}${i.value ? ` — ${i.value}` : ''} (${i.meta})`).join('\n');
        case 'steps':
          return b.items.map((s, i) => `${i + 1}. ${strip(s)}`).join('\n');
      }
    })
    .join('\n\n');
}
