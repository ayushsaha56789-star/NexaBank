export type HelpTopic = 'getting-started' | 'payments' | 'cards' | 'security' | 'accounts' | 'savings';

export interface HelpArticle {
  id: string;
  topic: HelpTopic;
  q: string;
  a: string;
  tags: string[];
  /** Optional in-app link that solves the question directly. */
  link?: { label: string; url: string };
}

export const HELP_TOPICS: { id: HelpTopic; label: string; icon: string; blurb: string }[] = [
  { id: 'getting-started', label: 'Getting started', icon: 'rocket', blurb: 'Set up your account and find your way around' },
  { id: 'payments', label: 'Payments & UPI', icon: 'send', blurb: 'Transfers, UPI, limits and failed payments' },
  { id: 'cards', label: 'Cards', icon: 'credit-card', blurb: 'Freeze, PIN, limits and international use' },
  { id: 'security', label: 'Security', icon: 'shield-check', blurb: 'Keep your account and money safe' },
  { id: 'accounts', label: 'Accounts & statements', icon: 'landmark', blurb: 'Balances, statements and interest' },
  { id: 'savings', label: 'Savings & deposits', icon: 'piggy-bank', blurb: 'Goals, fixed deposits and returns' },
];

export const HELP_ARTICLES: HelpArticle[] = [
  {
    id: 'first-transfer',
    topic: 'getting-started',
    q: 'How do I send my first transfer?',
    a: 'Open Transfers, choose a saved payee or add a new one with their account number and IFSC, enter the amount, review the details and confirm with your 4-digit MPIN. The guided flow explains every step, and the money usually arrives instantly over IMPS.',
    tags: ['transfer', 'send', 'neft', 'imps', 'payee'],
    link: { label: 'Start a transfer', url: '/app/transfers' },
  },
  {
    id: 'find-upi-id',
    topic: 'getting-started',
    q: 'Where can I find my UPI ID and QR code?',
    a: 'Go to UPI and open the “Receive” tab. Your UPI ID (for example aarav@nexa) and a personal QR code are shown there — share either one to receive money from any UPI app.',
    tags: ['upi', 'qr', 'receive', 'vpa'],
    link: { label: 'Open UPI', url: '/app/upi' },
  },
  {
    id: 'app-tour',
    topic: 'getting-started',
    q: 'Can I see the app tour again?',
    a: 'Yes. Open the profile menu in the top-right corner and choose “Take the tour”. You can also restart it from Settings → Demo & onboarding.',
    tags: ['tour', 'onboarding', 'guide', 'help'],
  },
  {
    id: 'upi-limit',
    topic: 'payments',
    q: 'What is the daily UPI limit?',
    a: 'You can send up to ₹1,00,000 per day over UPI, across a maximum of 20 transactions. For larger amounts, use a bank transfer (NEFT, RTGS or IMPS).',
    tags: ['upi', 'limit', 'daily', 'maximum'],
  },
  {
    id: 'failed-payment',
    topic: 'payments',
    q: 'My payment failed but money was debited. What now?',
    a: 'Don’t worry — failed UPI and IMPS payments are reversed automatically, usually within 48 hours (at most 5 working days as per NPCI rules). You’ll get a notification as soon as the refund is credited. If it hasn’t arrived after 5 days, raise a dispute from the transaction details.',
    tags: ['failed', 'refund', 'debited', 'reversal', 'dispute'],
  },
  {
    id: 'neft-imps',
    topic: 'payments',
    q: 'What’s the difference between IMPS, NEFT and RTGS?',
    a: 'IMPS is instant and available 24×7 up to ₹5 lakh. NEFT settles in half-hourly batches, 24×7, with no upper limit. RTGS is for ₹2 lakh and above and settles in real time. NexaBank picks the fastest option automatically, but you can choose one on the review screen.',
    tags: ['imps', 'neft', 'rtgs', 'transfer', 'speed'],
  },
  {
    id: 'freeze-card',
    topic: 'cards',
    q: 'How do I freeze my card if I lose it?',
    a: 'Open Cards, select the card and tap “Freeze”. It takes effect instantly and you can unfreeze it any time. If you think the card is stolen, also tap “Block card”. Blocking can’t be undone, and a replacement card is sent to you.',
    tags: ['freeze', 'lost', 'stolen', 'block', 'card'],
    link: { label: 'Manage cards', url: '/app/cards' },
  },
  {
    id: 'international',
    topic: 'cards',
    q: 'How do I enable my card for international use?',
    a: 'In Cards → Controls, switch on “International transactions”. You can also set separate limits for online, contactless and ATM use.',
    tags: ['international', 'abroad', 'forex', 'travel', 'controls'],
    link: { label: 'Card controls', url: '/app/cards' },
  },
  {
    id: 'change-pin',
    topic: 'cards',
    q: 'How do I change my MPIN?',
    a: 'Open Settings → Security and tap “Change” next to MPIN. Enter your current MPIN, then choose a new 4-digit one and confirm it. Your MPIN confirms transfers, UPI payments and card controls such as blocking a card.',
    tags: ['pin', 'mpin', 'change', 'reset', 'card', 'security'],
    link: { label: 'Open security settings', url: '/app/settings' },
  },
  {
    id: 'otp-safety',
    topic: 'security',
    q: 'Will NexaBank ever ask for my OTP or PIN?',
    a: 'Never. NexaBank staff will never ask for your OTP, PIN, CVV or password — by phone, SMS, email or chat. If someone does, it’s a scam: hang up and report it from Help Center → Report fraud.',
    tags: ['otp', 'fraud', 'scam', 'pin', 'phishing'],
  },
  {
    id: 'hide-balance',
    topic: 'security',
    q: 'How do I hide my balance on screen?',
    a: 'Tap the eye icon on your balance card, or choose “Hide balances” in the profile menu. Amounts stay blurred across the app until you turn it off.',
    tags: ['privacy', 'hide', 'balance', 'blur'],
  },
  {
    id: 'statement',
    topic: 'accounts',
    q: 'How do I download an account statement?',
    a: 'Open Accounts, choose the account and tap “Statement”. Pick a date range and download it as a CSV file, which opens in Excel or Google Sheets.',
    tags: ['statement', 'download', 'pdf', 'passbook'],
    link: { label: 'Go to accounts', url: '/app/accounts' },
  },
  {
    id: 'interest',
    topic: 'accounts',
    q: 'How much interest does my savings account earn?',
    a: 'Savings balances earn 3.5% a year on amounts up to ₹10 lakh and 4% above that. Interest is calculated daily and credited every quarter.',
    tags: ['interest', 'rate', 'savings'],
  },
  {
    id: 'fd',
    topic: 'savings',
    q: 'How do I open a fixed deposit?',
    a: 'Go to Savings & Goals and choose “Open FD”. Pick an amount (from ₹10,000) and a tenure — the calculator shows your maturity amount before you confirm. Senior citizens get an extra 0.5%.',
    tags: ['fd', 'fixed deposit', 'invest', 'tenure'],
    link: { label: 'Open an FD', url: '/app/savings' },
  },
  {
    id: 'goals',
    topic: 'savings',
    q: 'How do savings goals work?',
    a: 'A goal is a separate pot for something you’re saving towards — a trip, a gadget or an emergency fund. Add money whenever you like or set up auto-save; money in a goal still counts towards your net worth.',
    tags: ['goal', 'pot', 'save', 'auto-save'],
    link: { label: 'View goals', url: '/app/savings' },
  },
];
