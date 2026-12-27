import { ChangeDetectionStrategy, Component, DOCUMENT, DestroyRef, afterNextRender, computed, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../../core/services/auth.service';
import { ThemeService } from '../../core/services/theme.service';
import { ToastService } from '../../core/services/toast.service';
import { RevealDirective } from '../../shared/directives/reveal.directive';
import { BankCardVisual } from '../../shared/ui/bank-card';
import { Icon } from '../../shared/ui/icon';
import { Logo } from '../../shared/ui/logo';
import { ART_CARDS } from '../auth/auth-utils';

interface Tier {
  id: 'standard' | 'plus' | 'premier';
  name: string;
  monthly: number;
  blurb: string;
  features: string[];
  popular?: boolean;
  icon: string;
}

interface Faq {
  q: string;
  a: string;
}

@Component({
  selector: 'nx-landing',
  imports: [RouterLink, Icon, Logo, BankCardVisual, RevealDirective],
  templateUrl: './landing.html',
  styleUrl: './landing.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export default class LandingPage {
  protected readonly auth = inject(AuthService);
  protected readonly theme = inject(ThemeService);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);
  private readonly doc = inject(DOCUMENT);

  protected readonly cards = ART_CARDS;
  protected readonly year = new Date().getFullYear();

  protected readonly scrolled = signal(false);
  protected readonly menuOpen = signal(false);
  protected readonly demoBusy = signal(false);

  protected readonly nav = [
    { id: 'features', label: 'Features' },
    { id: 'security', label: 'Security' },
    { id: 'pricing', label: 'Pricing' },
    { id: 'faq', label: 'FAQ' },
  ];

  protected readonly stats = [
    { value: '2.4M+', label: 'Happy customers' },
    { value: '₹18,000 Cr', label: 'Moved every month' },
    { value: '4.9 ★', label: 'Average app rating' },
    { value: '₹0', label: 'Hidden fees, ever' },
  ];

  protected readonly steps = [
    { icon: 'smartphone', title: 'Sign up in minutes', text: 'Your name, mobile number and PAN. Video KYC is optional and takes 3 minutes.' },
    { icon: 'credit-card', title: 'Get your virtual card', text: 'Shop online straight away. Order a metal card whenever you like.' },
    { icon: 'sparkles', title: 'Let Nexa do the maths', text: 'Spending insights, bill reminders and savings nudges arrive automatically.' },
  ];

  protected readonly security = [
    { icon: 'lock-keyhole', title: '256-bit encryption', text: 'Every request is encrypted end-to-end, the same standard as the largest banks.' },
    { icon: 'fingerprint', title: 'Biometric login', text: 'Unlock with your face or fingerprint, plus a device-bound PIN.' },
    { icon: 'snowflake', title: 'Instant card freeze', text: 'Lost your card? Freeze it in one tap and unfreeze it just as fast.' },
    { icon: 'shield-check', title: 'Insured deposits', text: 'In a real launch, deposits would be held with a licensed partner bank and covered by DICGC up to ₹5 lakh. This demo holds no money.' },
  ];

  protected readonly testimonials = [
    { name: 'Priya Iyer', role: 'Founder, Chennai', initials: 'PI', grad: 'linear-gradient(135deg,#f472b6,#8b5cf6)', text: 'The spending breakdown made me realise I was paying for four streaming apps. Cancelled two in the same evening.' },
    { name: 'Arjun Mehta', role: 'Software engineer, Pune', initials: 'AM', grad: 'linear-gradient(135deg,#22d3ee,#3b82f6)', text: 'UPI that never times out, a card I can freeze from my lock screen, and the app actually looks good. Finally.' },
    { name: 'Sneha Reddy', role: 'Doctor, Hyderabad', initials: 'SR', grad: 'linear-gradient(135deg,#34d399,#0e9f8e)', text: 'Savings goals are my favourite. Our Goa trip fund filled itself up with round-ups before I noticed.' },
  ];

  protected readonly yearly = signal(false);
  protected readonly tiers: Tier[] = [
    {
      id: 'standard',
      name: 'Standard',
      monthly: 0,
      icon: 'wallet',
      blurb: 'Everything you need for everyday banking.',
      features: ['Zero-balance savings account', 'Unlimited UPI & IMPS', 'Virtual debit card', 'Spending analytics', '3 savings goals'],
    },
    {
      id: 'plus',
      name: 'Plus',
      monthly: 99,
      icon: 'gem',
      popular: true,
      blurb: 'For people who want their money to work harder.',
      features: ['Everything in Standard', '7% interest on savings', 'Metal debit card', 'Unlimited savings goals', 'Nexa AI insights', '2× reward points'],
    },
    {
      id: 'premier',
      name: 'Premier',
      monthly: 299,
      icon: 'crown',
      blurb: 'Premium travel and lifestyle perks.',
      features: ['Everything in Plus', 'Free airport lounge access', '0% forex markup', 'Priority 24×7 support', 'Personal relationship manager'],
    },
  ];
  protected readonly priceOf = (t: Tier) => (this.yearly() ? Math.round(t.monthly * 10) : t.monthly);

  protected readonly faqs: Faq[] = [
    {
      q: 'Is NexaBank a real bank?',
      a: this.auth.remote
        ? 'NexaBank is a demo app built to show a modern banking experience. All names, numbers and transactions are fictional and no real money moves. Accounts are kept on NexaBank’s demo server, so please don’t enter your real personal details.'
        : 'NexaBank is a demo app built to show a modern banking experience. All names, numbers and transactions are fictional, and nothing you enter leaves your browser.',
    },
    { q: 'How long does it take to open an account?', a: 'About two minutes. Enter your details, verify your mobile number with a one-time code, choose a password and you’re in, with a virtual card ready to use.' },
    { q: 'Is there a minimum balance?', a: 'No. Standard accounts have zero minimum balance and no monthly fees. Plus and Premier are optional upgrades you can cancel any time.' },
    { q: 'Can I use UPI with any app?', a: 'Yes. Your NexaBank UPI ID works with every UPI app and merchant QR code in India. You can also scan and pay right inside NexaBank.' },
    { q: 'What happens if I lose my card?', a: 'Open Cards and tap Freeze. The card is blocked instantly for all transactions. You can unfreeze it the same way, or order a replacement.' },
    { q: 'How does Nexa AI use my data?', a: 'Nexa AI only looks at your own transactions to answer your questions and spot savings. It never shares your data, and you can switch it off in Settings.' },
  ];
  protected readonly openFaq = signal(0);

  protected readonly cta = computed(() => (this.auth.isLoggedIn() ? { label: 'Go to dashboard', link: '/app/dashboard' } : { label: 'Open free account', link: '/register' }));

  constructor() {
    const destroyRef = inject(DestroyRef);
    afterNextRender(() => {
      const onScroll = () => this.scrolled.set(window.scrollY > 12);
      onScroll();
      window.addEventListener('scroll', onScroll, { passive: true });
      destroyRef.onDestroy(() => window.removeEventListener('scroll', onScroll));
    });
  }

  protected go(e: Event, id: string): void {
    e.preventDefault();
    this.menuOpen.set(false);
    this.doc.getElementById(id)?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  }

  protected toTop(e: Event): void {
    e.preventDefault();
    window.scrollTo({ top: 0, behavior: 'smooth' });
  }

  protected toggleTheme(e: MouseEvent): void {
    this.theme.toggle({ x: e.clientX, y: e.clientY });
  }

  protected async tryDemo(): Promise<void> {
    if (this.auth.isLoggedIn()) {
      await this.router.navigateByUrl('/app/dashboard');
      return;
    }
    this.demoBusy.set(true);
    try {
      await this.auth.demoLogin();
    } catch (e) {
      this.demoBusy.set(false);
      this.toast.error('Couldn’t start the demo', (e as Error).message);
      return;
    }
    this.toast.success('Welcome to the NexaBank demo', 'You’re signed in as Aarav Sharma.');
    await this.router.navigateByUrl('/app/dashboard');
  }

  protected toggleFaq(i: number): void {
    this.openFaq.update((o) => (o === i ? -1 : i));
  }
}
