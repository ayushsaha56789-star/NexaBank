import { HelpTopic } from '../../core/data/help-articles';

/**
 * Help Center content that lives next to the page rather than in core data:
 * step-by-step guides, numbered steps and actions for the core FAQ articles,
 * id aliases used by older deep links, and the (fictional) support contacts.
 */

export const SUPPORT = {
  phone: '1800-000-0000',
  email: 'support@nexabank.example',
  hours: 'Open 24×7, toll-free',
} as const;

/** Old or alternative ids that other pages link to → the real article id. */
export const ARTICLE_ALIASES: Record<string, string> = {
  'fixed-deposits': 'fd',
  'fixed-deposit': 'fd',
  'card-freeze': 'freeze-card',
  'upi-id': 'find-upi-id',
  'tour': 'app-tour',
  'transfer-modes': 'neft-imps',
  'refund': 'failed-payment',
};

export interface HelpLink {
  label: string;
  url: string;
  query?: Record<string, string>;
  icon?: string;
}

/** Numbered instructions for core articles (keyed by article id). */
export const ARTICLE_STEPS: Record<string, string[]> = {
  'first-transfer': [
    'Open Transfers from the sidebar.',
    'Pick a favourite or saved payee — or choose “Add payee” and enter their account number and IFSC.',
    'Enter the amount and check the suggested mode (IMPS, NEFT or RTGS).',
    'Review the details, then confirm with your 4-digit transaction PIN.',
  ],
  'find-upi-id': ['Open UPI from the sidebar.', 'Switch to the “My QR” tab.', 'Copy your UPI ID or download and share your QR code.'],
  'app-tour': ['Open the profile menu in the top-right corner.', 'Choose “Take the tour”.', 'Use Next and Back to move through each stop, or press Esc to leave.'],
  'upi-limit': ['Open UPI to see “Today’s UPI limit” and how much is left.', 'The limit resets at midnight.', 'For larger amounts, use Transfers (NEFT, RTGS or IMPS).'],
  'failed-payment': [
    'Open the transaction from Accounts or the dashboard and check its status.',
    'If it says “Failed”, the amount is reversed automatically — usually within 48 hours.',
    'Watch your notifications: we tell you as soon as the refund is credited.',
    'Still nothing after 5 working days? Raise a support ticket with the transaction reference.',
  ],
  'neft-imps': ['Start a transfer and enter the amount.', 'On the amount step, compare the modes and their arrival times.', 'Pick the mode you want — NexaBank pre-selects the fastest one.'],
  'freeze-card': [
    'Open Cards and swipe to the card.',
    'Tap “Freeze” under the card — it takes effect instantly.',
    'Found it? Tap “Unfreeze” to use it again.',
    'Think it was stolen? Choose “Block card” instead; a replacement is issued.',
  ],
  'international': ['Open Cards and select the card.', 'Scroll to “Card controls”.', 'Switch on international transactions and adjust your daily spend limit.'],
  'change-pin': ['Open Settings and choose Security.', 'Tap “Change” next to MPIN and enter your current MPIN.', 'Choose a new 4-digit MPIN (no repeated or sequential digits) and enter it again to confirm.'],
  'otp-safety': [
    'Never share an OTP, PIN, CVV or password — with anyone.',
    'If someone asks, hang up or stop replying.',
    'Freeze your cards if you think details have leaked.',
    'Report it to us with “Report fraud” on this page.',
  ],
  'hide-balance': ['Tap the eye icon on your balance card, or', 'open the profile menu and choose “Hide balances”.', 'Repeat the same step to show amounts again.'],
  statement: ['Open Accounts and select the account.', 'Tap “Statement” at the top of the page.', 'Pick a date range and choose “Download CSV”.'],
  interest: ['Open Accounts to see your savings balance.', 'Interest is calculated daily on the end-of-day balance.', 'It’s credited at the end of every quarter.'],
  fd: [
    'Open Savings & Goals.',
    'Choose “Open FD”.',
    'Enter the deposit amount (from ₹5,000) and pick a tenure.',
    'Check the maturity amount in the calculator, then confirm.',
  ],
  goals: ['Open Savings & Goals and choose “New goal”.', 'Name it, set a target amount and date.', 'Add money any time — progress updates instantly.'],
};

/** Article actions; these take precedence over the core article's own link (adds deep-link params). */
export const ARTICLE_ACTIONS: Record<string, HelpLink> = {
  fd: { label: 'Open an FD', url: '/app/savings', query: { fd: '1' }, icon: 'vault' },
  'freeze-card': { label: 'Freeze a card', url: '/app/cards', query: { freeze: '1' }, icon: 'snowflake' },
  'find-upi-id': { label: 'Open UPI', url: '/app/upi', icon: 'qr-code' },
  'app-tour': { label: 'Restart the tour', url: 'tour', icon: 'compass' },
  'upi-limit': { label: 'Open UPI', url: '/app/upi', icon: 'scan-line' },
  'failed-payment': { label: 'Check my transactions', url: '/app/accounts', icon: 'receipt' },
  'neft-imps': { label: 'Start a transfer', url: '/app/transfers', icon: 'send' },
  'change-pin': { label: 'Change my MPIN', url: '/app/settings', query: { section: 'security' }, icon: 'key-round' },
  'otp-safety': { label: 'Freeze my cards', url: '/app/cards', query: { freeze: '1' }, icon: 'snowflake' },
  'hide-balance': { label: 'Go to dashboard', url: '/app/dashboard', icon: 'layout-dashboard' },
  interest: { label: 'View accounts', url: '/app/accounts', icon: 'landmark' },
};

export interface HelpGuide {
  id: string;
  topic: HelpTopic;
  title: string;
  summary: string;
  icon: string;
  minutes: number;
  tags: string[];
  steps: { title: string; detail: string }[];
  action: HelpLink;
  /** Article ids worth reading next. */
  related: string[];
}

export const HELP_GUIDES: HelpGuide[] = [
  {
    id: 'transfer',
    topic: 'payments',
    title: 'Send money to a bank account',
    summary: 'Pay anyone with an Indian bank account using IMPS, NEFT or RTGS.',
    icon: 'send',
    minutes: 2,
    tags: ['transfer', 'send', 'imps', 'neft', 'rtgs', 'bank'],
    steps: [
      { title: 'Open Transfers', detail: 'Choose Transfers in the sidebar, or press Ctrl + K and type “transfer”.' },
      { title: 'Choose who to pay', detail: 'Tap a favourite, search your saved payees, or add a new one.' },
      { title: 'Enter the amount', detail: 'Use a quick amount or type your own. We suggest the fastest mode for it.' },
      { title: 'Review', detail: 'Check the payee, account, mode and charges. Add a note if you like.' },
      { title: 'Confirm with your PIN', detail: 'Enter your 4-digit transaction PIN. You get a receipt straight away.' },
    ],
    action: { label: 'Start a transfer', url: '/app/transfers', icon: 'send' },
    related: ['first-transfer', 'neft-imps', 'failed-payment'],
  },
  {
    id: 'add-payee',
    topic: 'payments',
    title: 'Add a new payee',
    summary: 'Save someone’s bank details once and pay them in a couple of taps.',
    icon: 'user-plus',
    minutes: 2,
    tags: ['payee', 'beneficiary', 'add', 'ifsc', 'account number'],
    steps: [
      { title: 'Open Transfers', detail: 'The first step lists your favourites and saved payees.' },
      { title: 'Tap “Add payee”', detail: 'It sits at the start of the favourites row and below the payee list.' },
      { title: 'Enter their details', detail: 'Account holder name, account number (twice) and IFSC. We look up the branch from the IFSC.' },
      { title: 'Add a nickname', detail: 'Optional — “Mum” or “Landlord” makes them easy to find later.' },
      { title: 'Save', detail: 'New payees are marked “New” so you can double-check the first payment.' },
    ],
    action: { label: 'Add a payee', url: '/app/transfers', icon: 'user-plus' },
    related: ['first-transfer', 'neft-imps'],
  },
  {
    id: 'upi-pay',
    topic: 'payments',
    title: 'Pay with UPI or scan a QR',
    summary: 'Pay a UPI ID, a phone contact or any UPI QR code at a shop.',
    icon: 'scan-line',
    minutes: 1,
    tags: ['upi', 'qr', 'scan', 'pay', 'merchant', 'vpa'],
    steps: [
      { title: 'Open UPI', detail: 'Choose UPI in the sidebar.' },
      { title: 'Scan or type', detail: 'Tap “Scan any UPI QR” to use the camera or upload a QR image — or enter a UPI ID.' },
      { title: 'Check the name', detail: 'We show the verified name behind the UPI ID. Make sure it’s who you expect.' },
      { title: 'Enter the amount', detail: 'Add a note if you like. Your remaining daily limit is shown underneath.' },
      { title: 'Confirm with your UPI PIN', detail: 'Only ever enter your PIN to send money — never to receive it.' },
    ],
    action: { label: 'Scan a QR', url: '/app/upi', query: { scan: '1' }, icon: 'scan-line' },
    related: ['find-upi-id', 'upi-limit', 'failed-payment'],
  },
  {
    id: 'freeze-card',
    topic: 'cards',
    title: 'Freeze or block a card',
    summary: 'Pause a misplaced card instantly, or block it for good if it’s stolen.',
    icon: 'snowflake',
    minutes: 1,
    tags: ['freeze', 'block', 'lost', 'stolen', 'card', 'fraud'],
    steps: [
      { title: 'Open Cards', detail: 'Swipe to the card you want to manage.' },
      { title: 'Tap “Freeze”', detail: 'All new payments are declined straight away. Recurring payments pause too.' },
      { title: 'Found it?', detail: 'Tap “Unfreeze” and the card works again instantly.' },
      { title: 'Stolen or compromised?', detail: 'Choose “Block card”. Blocking is permanent and a replacement card is issued.' },
    ],
    action: { label: 'Freeze a card', url: '/app/cards', query: { freeze: '1' }, icon: 'snowflake' },
    related: ['freeze-card', 'otp-safety', 'international'],
  },
  {
    id: 'pay-bill',
    topic: 'payments',
    title: 'Pay a bill or recharge',
    summary: 'Electricity, broadband, gas, DTH or mobile — fetched and paid in one place.',
    icon: 'receipt',
    minutes: 2,
    tags: ['bill', 'electricity', 'recharge', 'mobile', 'autopay', 'biller'],
    steps: [
      { title: 'Open Bill Payments', detail: 'Your saved billers and upcoming due dates are at the top.' },
      { title: 'Pick a biller', detail: 'Choose a saved biller — or “Add biller” and enter your customer number.' },
      { title: 'Fetch the bill', detail: 'We fetch the amount and due date from the provider.' },
      { title: 'Pay', detail: 'Choose the account to pay from and confirm with your PIN.' },
      { title: 'Turn on AutoPay', detail: 'Optional — we pay future bills on the due date so you never miss one.' },
    ],
    action: { label: 'Pay a bill', url: '/app/bills', icon: 'receipt' },
    related: ['failed-payment', 'statement'],
  },
  {
    id: 'open-fd',
    topic: 'savings',
    title: 'Open a fixed deposit',
    summary: 'Lock money away for a fixed term and earn a guaranteed rate.',
    icon: 'vault',
    minutes: 2,
    tags: ['fd', 'fixed deposit', 'invest', 'interest', 'tenure', 'maturity'],
    steps: [
      { title: 'Open Savings & Goals', detail: 'Your deposits are listed under “Your fixed deposits”.' },
      { title: 'Choose “Open FD”', detail: 'The fixed deposit calculator opens.' },
      { title: 'Set amount and tenure', detail: 'Start from ₹5,000. The rate and maturity amount update as you go.' },
      { title: 'Pick the account and nominee', detail: 'Money is moved from the account you choose.' },
      { title: 'Confirm', detail: 'Your FD appears immediately with its maturity date.' },
    ],
    action: { label: 'Open an FD', url: '/app/savings', query: { fd: '1' }, icon: 'vault' },
    related: ['fd', 'interest', 'goals'],
  },
  {
    id: 'set-budget',
    topic: 'accounts',
    title: 'Set a monthly budget',
    summary: 'Cap spending by category and get a nudge before you go over.',
    icon: 'target',
    minutes: 1,
    tags: ['budget', 'limit', 'spending', 'analytics', 'category'],
    steps: [
      { title: 'Open Analytics', detail: 'See where your money went this month, category by category.' },
      { title: 'Add a budget', detail: 'Choose to set a budget and pick a category such as Food or Shopping.' },
      { title: 'Set the limit', detail: 'Enter a monthly amount — we suggest one based on your recent spending.' },
      { title: 'Track it', detail: 'Progress bars turn amber near the limit and red when you go over.' },
    ],
    action: { label: 'Set a budget', url: '/app/analytics', query: { budget: 'new' }, icon: 'target' },
    related: ['goals', 'statement'],
  },
  {
    id: 'reset-onboarding',
    topic: 'getting-started',
    title: 'Replay the product tour',
    summary: 'Take the one-minute tour again to rediscover where everything lives.',
    icon: 'compass',
    minutes: 1,
    tags: ['tour', 'onboarding', 'welcome', 'reset', 'guide', 'walkthrough'],
    steps: [
      { title: 'Start the tour', detail: 'Use “Restart product tour” on this page, or “Take the tour” in the profile menu.' },
      { title: 'Follow the highlights', detail: 'Each stop points at a part of the app and explains it.' },
      { title: 'Move at your pace', detail: 'Use Next and Back, or the arrow keys. Press Esc to finish early.' },
      { title: 'Finish setup', detail: 'The “Get started” checklist on the dashboard tracks what’s left to try.' },
    ],
    action: { label: 'Restart product tour', url: 'tour', icon: 'compass' },
    related: ['app-tour', 'first-transfer', 'find-upi-id'],
  },
];

export type TicketCategory = 'payments' | 'cards' | 'account' | 'fraud' | 'app' | 'other';
export type TicketPriority = 'low' | 'normal' | 'high';
export type TicketStatus = 'open' | 'in-review' | 'resolved';

export interface SupportTicket {
  id: string;
  category: TicketCategory;
  subject: string;
  description: string;
  reference?: string;
  priority: TicketPriority;
  status: TicketStatus;
  createdAt: string;
  updatedAt: string;
}

export const TICKET_CATEGORIES: { id: TicketCategory; label: string; icon: string }[] = [
  { id: 'payments', label: 'Payment or transfer', icon: 'send' },
  { id: 'cards', label: 'Card', icon: 'credit-card' },
  { id: 'account', label: 'Account or statement', icon: 'landmark' },
  { id: 'fraud', label: 'Fraud or suspicious activity', icon: 'shield-alert' },
  { id: 'app', label: 'App problem', icon: 'smartphone' },
  { id: 'other', label: 'Something else', icon: 'circle-help' },
];

export const TICKET_STATUS: Record<TicketStatus, { label: string; tone: string; icon: string }> = {
  open: { label: 'Open', tone: 'info', icon: 'inbox' },
  'in-review': { label: 'In review', tone: 'warn', icon: 'clock' },
  resolved: { label: 'Resolved', tone: 'success', icon: 'circle-check' },
};

export const FRAUD_CHECKLIST = [
  'Freeze your cards right away — you can unfreeze them later.',
  'Don’t share OTPs, PINs or passwords, even with someone claiming to be from NexaBank.',
  'Note the transaction references and the time you noticed.',
  'Change your login password and transaction PIN.',
  'Call us or raise a fraud ticket — we respond to these first.',
];
