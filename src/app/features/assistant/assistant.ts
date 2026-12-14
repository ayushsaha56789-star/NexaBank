import { DatePipe } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  afterRenderEffect,
  computed,
  effect,
  inject,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { BankStore } from '../../core/services/bank.store';
import { OnboardingService } from '../../core/services/onboarding.service';
import { StorageService } from '../../core/services/storage.service';
import { ToastService } from '../../core/services/toast.service';
import { Icon } from '../../shared/ui/icon';
import { copyText } from '../../shared/utils/files';
import { Block, NexaAction, NexaAnswer, answer, answerText } from './nexa-engine';

interface ChatMsg {
  id: string;
  role: 'user' | 'nexa';
  text?: string;
  answer?: NexaAnswer;
  at: string;
  /** Units shown when the user pressed Stop. Undefined means the full answer. */
  cut?: number;
  feedback?: 'up' | 'down';
}

interface Seg {
  t: string;
  b: boolean;
}

type View =
  | { kind: 'text'; segs: Seg[] }
  | { kind: 'note'; tone: string; segs: Seg[] }
  | { kind: 'steps'; items: Seg[][] }
  | Exclude<Block, { kind: 'text' | 'note' | 'steps' }>;

interface MsgView {
  msg: ChatMsg;
  blocks: View[];
  streaming: boolean;
  /** Actions and follow-ups appear once the answer has finished. */
  complete: boolean;
}

const MAX_MESSAGES = 60;
const TICK_MS = 30;

/** Split `**bold**` markup into segments, keeping at most `max` words. */
function segs(text: string, max = Infinity): Seg[] {
  const out: Seg[] = [];
  let budget = max;
  for (const part of text.split(/(\*\*[^*]+\*\*)/).filter(Boolean)) {
    const bold = part.length > 4 && part.startsWith('**') && part.endsWith('**');
    const body = bold ? part.slice(2, -2) : part;
    if (budget === Infinity) {
      out.push({ t: body, b: bold });
      continue;
    }
    let acc = '';
    for (const tk of body.split(/(\s+)/)) {
      if (!tk) continue;
      if (/^\s+$/.test(tk)) {
        acc += tk;
        continue;
      }
      if (budget <= 0) break;
      acc += tk;
      budget--;
    }
    if (acc) out.push({ t: acc, b: bold });
    if (budget <= 0) break;
  }
  return out;
}

const words = (text: string) => text.replace(/\*\*/g, '').split(/\s+/).filter(Boolean).length;

/** Streaming units: one per word of a paragraph, one per other block. */
const unitsOf = (a: NexaAnswer) => a.blocks.reduce((s, b) => s + (b.kind === 'text' ? words(b.text) : 1), 0);

function render(a: NexaAnswer, shown: number): View[] {
  const out: View[] = [];
  let left = shown;
  for (const b of a.blocks) {
    if (left <= 0) break;
    switch (b.kind) {
      case 'text':
        out.push({ kind: 'text', segs: segs(b.text, left) });
        left -= words(b.text);
        continue;
      case 'note':
        out.push({ kind: 'note', tone: b.tone, segs: segs(b.text) });
        break;
      case 'steps':
        out.push({ kind: 'steps', items: b.items.map((s) => segs(s)) });
        break;
      default:
        out.push(b);
    }
    left -= 1;
  }
  return out;
}

const uid = () => Date.now().toString(36) + Math.random().toString(36).slice(2, 7);

@Component({
  selector: 'nx-assistant',
  imports: [Icon, DatePipe],
  templateUrl: './assistant.html',
  styleUrl: './assistant.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class AssistantPage {
  protected readonly store = inject(BankStore);
  private readonly toast = inject(ToastService);
  private readonly onboarding = inject(OnboardingService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly chat = inject(StorageService).persisted<ChatMsg[]>('assistant:chat', []);
  protected readonly draft = signal('');
  protected readonly thinking = signal(false);
  private readonly streamingId = signal<string | null>(null);
  private readonly streamShown = signal(0);
  protected readonly busy = computed(() => this.thinking() || this.streamingId() !== null);

  protected readonly firstName = computed(() => this.store.profile()?.firstName ?? 'there');

  private readonly scroller = viewChild<ElementRef<HTMLElement>>('scroller');
  private readonly input = viewChild<ElementRef<HTMLTextAreaElement>>('input');
  private stick = true;
  private thinkTimer?: ReturnType<typeof setTimeout>;
  private streamTimer?: ReturnType<typeof setInterval>;
  private readonly fullCache = new Map<string, View[]>();

  protected readonly heroCards = [
    { icon: 'wallet', title: 'Balance overview', q: 'What’s my balance?' },
    { icon: 'chart-pie', title: 'This month’s spending', q: 'How much did I spend this month?' },
    { icon: 'receipt', title: 'Bills due', q: 'Which bills are due?' },
    { icon: 'credit-card', title: 'Credit card', q: 'When is my credit card bill due?' },
    { icon: 'target', title: 'Savings goals', q: 'How are my savings goals doing?' },
    { icon: 'lightbulb', title: 'Ways to save', q: 'Give me tips to save more' },
  ];

  protected readonly topics = [
    { icon: 'chart-column', label: 'Your money', qs: ['Where do I spend the most?', 'Am I within budget?', 'Do I have any subscriptions?'] },
    { icon: 'calendar-clock', label: 'Bills & cards', qs: ['Which of my bills can I put on AutoPay?', 'Show my recent transactions', 'When did I last pay Priya?'] },
    { icon: 'piggy-bank', label: 'Savings', qs: ['When does my FD mature?', 'Which savings goal should I add money to?', 'How do I open an FD?'] },
    { icon: 'shield-check', label: 'How-to & safety', qs: ['How do I use UPI?', 'How do I add a payee?', 'I see a payment I don’t recognise'] },
  ];

  protected readonly views = computed<MsgView[]>(() => {
    const streaming = this.streamingId();
    const shown = this.streamShown();
    return this.chat().map((msg) => {
      if (msg.role === 'user' || !msg.answer) return { msg, blocks: [], streaming: false, complete: true };
      if (msg.id === streaming) return { msg, blocks: render(msg.answer, shown), streaming: true, complete: false };
      if (msg.cut !== undefined) return { msg, blocks: render(msg.answer, msg.cut), streaming: false, complete: true };
      let full = this.fullCache.get(msg.id);
      if (!full) this.fullCache.set(msg.id, (full = render(msg.answer, Infinity)));
      return { msg, blocks: full, streaming: false, complete: true };
    });
  });

  /** Follow-up chips belong to the latest answer only. */
  protected readonly lastNexaId = computed(() => {
    const msgs = this.chat();
    for (let i = msgs.length - 1; i >= 0; i--) if (msgs[i].role === 'nexa') return msgs[i].id;
    return null;
  });

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      clearTimeout(this.thinkTimer);
      clearInterval(this.streamTimer);
    });

    // ?q=<question> deep link (the dashboard insight card uses this).
    const params = toSignal(this.route.queryParamMap);
    effect(() => {
      const p = params();
      if (!this.store.ready() || !p) return;
      const q = p.get('q')?.trim();
      if (!q) return;
      untracked(() => {
        this.ask(q);
        this.router.navigate([], { relativeTo: this.route, queryParams: {}, replaceUrl: true });
      });
    });

    // Keep the newest message in view unless the reader has scrolled up.
    afterRenderEffect(() => {
      this.streamShown();
      this.thinking();
      const el = this.scroller()?.nativeElement;
      if (!el) return;
      if (!this.chat().length && !this.thinking()) el.scrollTop = 0;
      else if (this.stick) el.scrollTop = el.scrollHeight;
    });
  }

  protected onScroll(): void {
    const el = this.scroller()?.nativeElement;
    if (el) this.stick = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
  }

  protected onInput(e: Event): void {
    const el = e.target as HTMLTextAreaElement;
    this.draft.set(el.value);
    this.autosize(el);
  }

  protected onKeydown(e: KeyboardEvent): void {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
      e.preventDefault();
      this.send();
    }
  }

  protected send(): void {
    const q = this.draft().trim();
    if (!q || this.busy()) return;
    this.draft.set('');
    const el = this.input()?.nativeElement;
    if (el) {
      el.value = '';
      this.autosize(el);
    }
    this.ask(q);
  }

  protected ask(q: string): void {
    if (this.busy()) this.stop();
    this.stick = true;
    this.push({ id: uid(), role: 'user', text: q, at: new Date().toISOString() });
    this.onboarding.complete('assistant');
    this.thinking.set(true);
    this.thinkTimer = setTimeout(() => {
      this.thinking.set(false);
      const s = this.store;
      const a = answer(q, {
        profile: s.profile(),
        accounts: s.accounts(),
        transactions: s.transactions(),
        payees: s.payees(),
        cards: s.cards(),
        billers: s.billers(),
        goals: s.goals(),
        upiContacts: s.upiContacts(),
        budgets: s.budgets(),
        now: new Date(),
      });
      const id = uid();
      this.push({ id, role: 'nexa', answer: a, at: new Date().toISOString() });
      this.stream(id, unitsOf(a));
    }, 500 + Math.random() * 400);
  }

  private stream(id: string, total: number): void {
    const step = Math.max(1, Math.ceil(total / 90));
    this.streamShown.set(0);
    this.streamingId.set(id);
    clearInterval(this.streamTimer);
    this.streamTimer = setInterval(() => {
      const next = this.streamShown() + step;
      if (next >= total) {
        clearInterval(this.streamTimer);
        this.streamingId.set(null);
        this.streamShown.set(0);
      } else {
        this.streamShown.set(next);
      }
    }, TICK_MS);
  }

  protected stop(): void {
    if (this.thinking()) {
      clearTimeout(this.thinkTimer);
      this.thinking.set(false);
      return;
    }
    const id = this.streamingId();
    if (!id) return;
    clearInterval(this.streamTimer);
    const shown = Math.max(1, this.streamShown());
    this.chat.update((msgs) => msgs.map((m) => (m.id === id ? { ...m, cut: shown } : m)));
    this.streamingId.set(null);
    this.streamShown.set(0);
  }

  protected newChat(): void {
    this.stop();
    const backup = this.chat();
    if (!backup.length) return;
    this.chat.set([]);
    this.fullCache.clear();
    this.input()?.nativeElement.focus();
    this.toast.info('New chat started', 'Your previous conversation was cleared.', { label: 'Undo', run: () => this.chat.set(backup) });
  }

  protected run(a: NexaAction): void {
    if (a.ask) this.ask(a.ask);
    else if (a.link) this.router.navigateByUrl(a.link);
  }

  protected open(link: string | undefined): void {
    if (link) this.router.navigateByUrl(link);
  }

  protected async copy(m: ChatMsg): Promise<void> {
    const text = m.answer ? answerText(m.answer) : (m.text ?? '');
    const ok = await copyText(text);
    if (ok) this.toast.success('Copied to clipboard');
    else this.toast.error('Couldn’t copy', 'Your browser blocked clipboard access.');
  }

  protected rate(m: ChatMsg, v: 'up' | 'down'): void {
    const next = m.feedback === v ? undefined : v;
    this.chat.update((msgs) => msgs.map((x) => (x.id === m.id ? { ...x, feedback: next } : x)));
    if (next) this.toast.success('Thanks for the feedback', next === 'up' ? 'Glad that helped.' : 'Noted. Feedback stays on this device in the demo.');
  }

  private push(m: ChatMsg): void {
    this.chat.update((msgs) => [...msgs, m].slice(-MAX_MESSAGES));
  }

  private autosize(el: HTMLTextAreaElement): void {
    el.style.height = 'auto';
    el.style.height = Math.min(el.scrollHeight, 160) + 'px';
  }
}
