import { DatePipe, NgTemplateOutlet } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, inject, signal, untracked } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, ParamMap, Router, RouterLink } from '@angular/router';
import { HELP_ARTICLES, HELP_TOPICS, HelpArticle, HelpTopic } from '../../core/data/help-articles';
import { BankStore } from '../../core/services/bank.store';
import { OnboardingService } from '../../core/services/onboarding.service';
import { StorageService } from '../../core/services/storage.service';
import { ToastService } from '../../core/services/toast.service';
import { Icon } from '../../shared/ui/icon';
import { Modal } from '../../shared/ui/modal';
import { copyText, makeRef } from '../../shared/utils/files';
import {
  ARTICLE_ACTIONS,
  ARTICLE_ALIASES,
  ARTICLE_STEPS,
  FRAUD_CHECKLIST,
  HELP_GUIDES,
  HelpGuide,
  HelpLink,
  SUPPORT,
  SupportTicket,
  TICKET_CATEGORIES,
  TICKET_STATUS,
  TicketCategory,
  TicketPriority,
} from './help-guides';

type View = { kind: 'article'; id: string } | { kind: 'guide'; id: string } | null;
type Feedback = Record<string, 'yes' | 'no'>;
type TicketField = 'category' | 'subject' | 'description' | 'reference';

interface SearchHit {
  kind: 'article' | 'guide';
  id: string;
  title: string;
  snippet: string;
  icon: string;
  topic: string;
  score: number;
}

const TOPIC = Object.fromEntries(HELP_TOPICS.map((t) => [t.id, t])) as Record<HelpTopic, (typeof HELP_TOPICS)[number]>;
const POPULAR = ['failed-payment', 'upi-limit', 'freeze-card', 'statement', 'otp-safety'];

@Component({
  selector: 'nx-help',
  imports: [Icon, Modal, RouterLink, DatePipe, NgTemplateOutlet],
  templateUrl: './help.html',
  styleUrl: './help.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class HelpPage {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly toast = inject(ToastService);
  private readonly store = inject(BankStore);
  private readonly onboarding = inject(OnboardingService);
  private readonly storage = inject(StorageService);

  protected readonly topics = HELP_TOPICS;
  protected readonly topicMap = TOPIC;
  protected readonly guides = HELP_GUIDES;
  protected readonly support = SUPPORT;
  protected readonly fraudChecklist = FRAUD_CHECKLIST;
  protected readonly ticketCategories = TICKET_CATEGORIES;
  protected readonly ticketStatus = TICKET_STATUS;
  protected readonly popular = POPULAR.map((id) => HELP_ARTICLES.find((a) => a.id === id)!).filter(Boolean);
  protected readonly firstName = computed(() => this.store.profile()?.firstName ?? '');

  // ── Browse / search ──
  protected readonly query = signal('');
  protected readonly topic = signal<HelpTopic | null>(null);
  protected readonly openFaq = signal<string | null>(null);
  protected readonly view = signal<View>(null);

  protected readonly topicCounts = computed(() => {
    const counts: Partial<Record<HelpTopic, number>> = {};
    for (const a of HELP_ARTICLES) counts[a.topic] = (counts[a.topic] ?? 0) + 1;
    for (const g of HELP_GUIDES) counts[g.topic] = (counts[g.topic] ?? 0) + 1;
    return counts;
  });

  protected readonly faqs = computed(() => {
    const t = this.topic();
    return t ? HELP_ARTICLES.filter((a) => a.topic === t) : HELP_ARTICLES;
  });
  protected readonly topicGuides = computed(() => {
    const t = this.topic();
    return t ? HELP_GUIDES.filter((g) => g.topic === t) : HELP_GUIDES;
  });

  protected readonly results = computed<SearchHit[]>(() => {
    const terms = normalise(this.query()).split(' ').filter((w) => w.length > 1);
    if (!terms.length) return [];
    const t = this.topic();
    const hits: SearchHit[] = [];
    for (const a of HELP_ARTICLES) {
      if (t && a.topic !== t) continue;
      const score = scoreText(terms, a.q, [a.a, ...(ARTICLE_STEPS[a.id] ?? [])].join(' '), a.tags);
      if (score) hits.push({ kind: 'article', id: a.id, title: a.q, snippet: a.a, icon: TOPIC[a.topic].icon, topic: TOPIC[a.topic].label, score });
    }
    for (const g of HELP_GUIDES) {
      if (t && g.topic !== t) continue;
      const body = [g.summary, ...g.steps.map((s) => `${s.title} ${s.detail}`)].join(' ');
      const score = scoreText(terms, g.title, body, g.tags);
      if (score) hits.push({ kind: 'guide', id: g.id, title: g.title, snippet: g.summary, icon: g.icon, topic: 'Step-by-step guide', score });
    }
    return hits.sort((a, b) => b.score - a.score).slice(0, 12);
  });

  // ── Article / guide view ──
  protected readonly article = computed(() => {
    const v = this.view();
    return v?.kind === 'article' ? (HELP_ARTICLES.find((a) => a.id === v.id) ?? null) : null;
  });
  protected readonly guide = computed(() => {
    const v = this.view();
    return v?.kind === 'guide' ? (HELP_GUIDES.find((g) => g.id === v.id) ?? null) : null;
  });
  protected readonly articleSteps = computed(() => {
    const a = this.article();
    return a ? (ARTICLE_STEPS[a.id] ?? []) : [];
  });
  protected readonly action = computed<HelpLink | null>(() => {
    const a = this.article();
    if (a) return ARTICLE_ACTIONS[a.id] ?? (a.link ? { ...a.link, icon: 'arrow-right' } : null);
    return this.guide()?.action ?? null;
  });
  /** Related reading: same topic first, then guides that mention the article. */
  protected readonly related = computed<{ kind: 'article' | 'guide'; id: string; title: string; icon: string }[]>(() => {
    const a = this.article();
    const g = this.guide();
    if (a) {
      const sameTopic = HELP_ARTICLES.filter((x) => x.topic === a.topic && x.id !== a.id).map((x) => ({ kind: 'article' as const, id: x.id, title: x.q, icon: 'file-text' }));
      const guides = HELP_GUIDES.filter((x) => x.related.includes(a.id)).map((x) => ({ kind: 'guide' as const, id: x.id, title: x.title, icon: x.icon }));
      return [...guides.slice(0, 2), ...sameTopic].slice(0, 5);
    }
    if (g) {
      const arts = g.related.map((id) => HELP_ARTICLES.find((x) => x.id === id)).filter((x): x is HelpArticle => !!x);
      const more = HELP_GUIDES.filter((x) => x.topic === g.topic && x.id !== g.id);
      return [
        ...arts.map((x) => ({ kind: 'article' as const, id: x.id, title: x.q, icon: 'file-text' })),
        ...more.map((x) => ({ kind: 'guide' as const, id: x.id, title: x.title, icon: x.icon })),
      ].slice(0, 5);
    }
    return [];
  });

  // ── Feedback ──
  protected readonly feedback = this.storage.persisted<Feedback>('help-feedback', {});
  protected readonly viewKey = computed(() => {
    const v = this.view();
    return v ? `${v.kind}:${v.id}` : '';
  });
  protected readonly vote = computed(() => this.feedback()[this.viewKey()] ?? null);

  // ── Tickets ──
  protected readonly tickets = this.storage.persisted<SupportTicket[]>('help-tickets', []);
  protected readonly openTickets = computed(() => this.tickets().filter((t) => t.status !== 'resolved').length);
  protected readonly expandedTicket = signal<string | null>(null);
  protected readonly ticketOpen = signal(false);
  protected readonly ticketTried = signal(false);
  protected readonly busy = signal(false);
  protected readonly tCategory = signal<TicketCategory | ''>('');
  protected readonly tSubject = signal('');
  protected readonly tDescription = signal('');
  protected readonly tReference = signal('');
  protected readonly tPriority = signal<TicketPriority>('normal');
  protected readonly ticketErrors = computed<Record<TicketField, string>>(() => {
    const subject = this.tSubject().trim();
    const desc = this.tDescription().trim();
    const ref = this.tReference().trim();
    return {
      category: this.tCategory() ? '' : 'Choose what this is about',
      subject: !subject ? 'Add a short subject' : subject.length < 6 ? 'Make it a little longer (6+ characters)' : '',
      description: !desc ? 'Tell us what happened' : desc.length < 20 ? `Add a few more details (${20 - desc.length} more characters)` : '',
      reference: ref && !/^[A-Za-z0-9-]{6,24}$/.test(ref) ? 'References are 6–24 letters or numbers' : '',
    };
  });
  protected readonly ticketValid = computed(() => Object.values(this.ticketErrors()).every((e) => !e));

  // Deep links: ?article=<id> ?guide=<id> ?q=<search> ?topic=<id> ?ticket=1 (&ref=<txn ref>)
  private readonly params = toSignal(this.route.queryParamMap);

  constructor() {
    effect(() => {
      const p = this.params();
      if (!p?.keys.length) return;
      untracked(() => this.applyParams(p));
    });
  }

  private applyParams(p: ParamMap): void {
    const article = p.get('article');
    const guide = p.get('guide');
    const q = p.get('q');
    const topic = p.get('topic');
    if (topic) {
      if (topic in TOPIC) this.topic.set(topic as HelpTopic);
      else this.toast.warning('Topic not found', 'Showing all help topics instead.');
    }
    if (q !== null) {
      this.query.set(q);
      this.view.set(null);
    }
    if (article) {
      const id = ARTICLE_ALIASES[article] ?? article;
      if (HELP_ARTICLES.some((a) => a.id === id)) this.open('article', id);
      else {
        this.toast.warning('Article not found', 'Try searching for it instead.');
        this.query.set(article.replace(/-/g, ' '));
        this.view.set(null);
      }
    } else if (guide) {
      if (HELP_GUIDES.some((g) => g.id === guide)) this.open('guide', guide);
      else this.toast.warning('Guide not found', 'Here are all our step-by-step guides.');
    }
    if (p.get('ticket') === '1') {
      const ref = p.get('ref');
      this.openTicket(ref ? 'payments' : '', ref ? `Problem with transaction ${ref}` : '', ref ?? '');
    }
    this.router.navigate([], { relativeTo: this.route, queryParams: {}, replaceUrl: true });
  }

  // ── Browse actions ──
  protected setQuery(e: Event): void {
    this.query.set((e.target as HTMLInputElement).value);
  }

  protected clearSearch(): void {
    this.query.set('');
  }

  protected pickTopic(id: HelpTopic): void {
    this.topic.update((t) => (t === id ? null : id));
    this.openFaq.set(null);
  }

  protected toggleFaq(id: string): void {
    this.openFaq.update((x) => (x === id ? null : id));
  }

  protected open(kind: 'article' | 'guide', id: string): void {
    this.view.set({ kind, id });
    this.scrollTop();
  }

  protected back(): void {
    this.view.set(null);
    this.scrollTop();
  }

  protected runAction(link: HelpLink): void {
    if (link.url === 'tour') {
      this.restartTour();
      return;
    }
    this.router.navigate([link.url], { queryParams: link.query ?? {} });
  }

  protected rate(v: 'yes' | 'no'): void {
    const key = this.viewKey();
    if (!key) return;
    this.feedback.update((f) => ({ ...f, [key]: v }));
    if (v === 'yes') this.toast.success('Thanks for the feedback', 'Glad that helped.');
  }

  protected changeVote(): void {
    const key = this.viewKey();
    this.feedback.update(({ [key]: _, ...rest }) => rest);
  }

  // ── Contact ──
  protected chat(): void {
    this.router.navigateByUrl('/app/assistant');
  }

  protected async copyPhone(): Promise<void> {
    const ok = await copyText(SUPPORT.phone);
    if (ok) this.toast.success('Number copied', `${SUPPORT.phone} · ${SUPPORT.hours}`);
    else this.toast.info(`Call ${SUPPORT.phone}`, SUPPORT.hours);
  }

  protected async copyEmail(): Promise<void> {
    const ok = await copyText(SUPPORT.email);
    if (ok) this.toast.success('Email address copied', SUPPORT.email);
    else this.toast.info(`Write to ${SUPPORT.email}`, 'We reply within one working day.');
  }

  protected restartTour(): void {
    this.toast.info('Starting the tour', 'Taking you to the dashboard…');
    void this.onboarding.startTour();
  }

  // ── Tickets ──
  protected openTicket(category: TicketCategory | '' = '', subject = '', reference = ''): void {
    this.tCategory.set(category);
    this.tSubject.set(subject);
    this.tDescription.set('');
    this.tReference.set(reference);
    this.tPriority.set(category === 'fraud' ? 'high' : 'normal');
    this.ticketTried.set(false);
    this.ticketOpen.set(true);
  }

  protected ticketErr(f: TicketField): string {
    return this.ticketTried() ? this.ticketErrors()[f] : '';
  }

  protected setField(sig: { set(v: string): void }, e: Event): void {
    sig.set((e.target as HTMLInputElement).value);
  }

  protected setCategory(e: Event): void {
    const v = (e.target as HTMLSelectElement).value as TicketCategory;
    this.tCategory.set(v);
    if (v === 'fraud') this.tPriority.set('high');
  }

  protected async submitTicket(): Promise<void> {
    this.ticketTried.set(true);
    if (!this.ticketValid() || this.busy()) return;
    this.busy.set(true);
    await new Promise((r) => setTimeout(r, 600));
    const now = new Date().toISOString();
    const ticket: SupportTicket = {
      id: makeRef('TKT'),
      category: this.tCategory() as TicketCategory,
      subject: this.tSubject().trim(),
      description: this.tDescription().trim(),
      reference: this.tReference().trim().toUpperCase() || undefined,
      priority: this.tPriority(),
      status: 'open',
      createdAt: now,
      updatedAt: now,
    };
    this.tickets.update((list) => [ticket, ...list]);
    this.busy.set(false);
    this.ticketOpen.set(false);
    this.expandedTicket.set(ticket.id);
    const eta = ticket.priority === 'high' ? 'within 2 hours' : 'within 1 working day';
    this.toast.success('Ticket raised', `${ticket.id} · We’ll get back to you ${eta}.`);
    void this.store.notify({ kind: 'info', title: 'Support ticket raised', body: `${ticket.id} · ${ticket.subject}`, link: '/app/help' });
    setTimeout(() => document.getElementById('your-tickets')?.scrollIntoView({ behavior: 'smooth', block: 'start' }), 80);
  }

  protected toggleTicket(id: string): void {
    this.expandedTicket.update((x) => (x === id ? null : id));
  }

  protected setStatus(t: SupportTicket, status: SupportTicket['status']): void {
    this.tickets.update((list) => list.map((x) => (x.id === t.id ? { ...x, status, updatedAt: new Date().toISOString() } : x)));
    this.toast.success(status === 'resolved' ? 'Ticket closed' : 'Ticket reopened', t.id);
  }

  protected categoryLabel(id: TicketCategory): string {
    return TICKET_CATEGORIES.find((c) => c.id === id)?.label ?? id;
  }

  protected categoryIcon(id: TicketCategory): string {
    return TICKET_CATEGORIES.find((c) => c.id === id)?.icon ?? 'inbox';
  }

  private scrollTop(): void {
    window.scrollTo({ top: 0, behavior: 'smooth' });
  }

  protected readonly guideById = (id: string): HelpGuide | undefined => HELP_GUIDES.find((g) => g.id === id);
}

function normalise(s: string): string {
  return s
    .toLowerCase()
    .replace(/[’']/g, '')
    .replace(/[^a-z0-9₹ ]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

/** Simple weighted match: title > tags > body. Every term must match somewhere. */
function scoreText(terms: string[], title: string, body: string, tags: string[]): number {
  const t = normalise(title);
  const b = normalise(body);
  const g = normalise(tags.join(' '));
  let score = 0;
  for (const term of terms) {
    const s = (t.includes(term) ? 5 : 0) + (g.includes(term) ? 4 : 0) + (b.includes(term) ? 1 : 0);
    if (!s) return 0;
    score += s;
  }
  return score;
}
