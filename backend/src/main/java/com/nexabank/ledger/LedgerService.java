package com.nexabank.ledger;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.nexabank.auth.AuthErrors;
import com.nexabank.auth.User;
import com.nexabank.auth.UserRepository;
import com.nexabank.common.ApiException;
import com.nexabank.common.Ids;
import com.nexabank.common.Money;
import com.nexabank.common.Text;

/**
 * The only code that changes a balance. Every change writes one journal row with the balance
 * after it, in the same transaction.
 *
 * <p>Locking: a money operation first calls {@link #lockCustomer} (the user row, FOR UPDATE),
 * then {@link #debit}/{@link #credit} lock the account rows. One customer's money operations
 * therefore run one at a time, so a limit check ("today's UPI total") and the debit it guards
 * can't interleave with another request, and every path takes locks in the same order (user,
 * then accounts), which rules out deadlocks between them. {@code debit} and {@code credit}
 * refuse to run without the customer lock.
 *
 * <p>Object-level authorization: every account is looked up by id <em>and</em> owner, so
 * another customer's account id answers 404, exactly like an id that does not exist.
 */
@Service
public class LedgerService {

    public static final String DEFAULT_IFSC = "NEXA0001024";
    public static final String DEFAULT_BRANCH = "Koramangala, Bengaluru";

    /** Days and daily limits are Indian days. */
    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    /** More accounts than any real customer holds; stops a script opening deposits in a loop. */
    static final int MAX_ACCOUNTS = 30;

    private static final Set<String> TYPES = Set.of(Account.SAVINGS, Account.SALARY, Account.FIXED_DEPOSIT,
            Account.CURRENT);
    private static final int NAME_MAX = 80;
    private static final int NOMINEE_MAX = 100;
    private static final int BRANCH_MAX = 100;

    private final AccountRepository accounts;
    private final LedgerEntryRepository entries;
    private final UserRepository users;
    private final Clock clock;

    public LedgerService(AccountRepository accounts, LedgerEntryRepository entries, UserRepository users,
            Clock clock) {
        this.accounts = accounts;
        this.entries = entries;
        this.users = users;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- locking

    /**
     * Locks the customer's user row for the rest of the transaction and checks the customer is
     * still active (a locked or closed profile can't move money, even with a valid token).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public User lockCustomer(String userId) {
        User user = users.lockById(userId).orElseThrow(AuthErrors::sessionExpired);
        if (!user.isActive()) {
            throw AuthErrors.accountDisabled();
        }
        if (!holdsLock(userId)) {
            TransactionSynchronizationManager.registerSynchronization(new CustomerLock(userId));
        }
        return user;
    }

    /**
     * True if this transaction called {@link #lockCustomer} for {@code userId}. Synchronizations
     * are suspended when a REQUIRES_NEW transaction starts, so a lock taken by an outer
     * transaction does not count inside an inner one, which is correct: the inner one has its
     * own connection and does not hold the lock.
     */
    public static boolean holdsLock(String userId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return false;
        }
        for (TransactionSynchronization s : TransactionSynchronizationManager.getSynchronizations()) {
            if (s instanceof CustomerLock lock && lock.userId().equals(userId)) {
                return true;
            }
        }
        return false;
    }

    private static void requireLock(String userId) {
        if (!holdsLock(userId)) {
            throw new IllegalStateException("Money moved without the customer lock; call lockCustomer first");
        }
    }

    /** Marker: this transaction holds the user row lock of {@code userId}. */
    private record CustomerLock(String userId) implements TransactionSynchronization {
    }

    // ---------------------------------------------------------------- postings

    /**
     * Takes money out of an account the customer owns: it must be open, not a fixed deposit,
     * and hold at least the amount. 404 for an account that isn't theirs.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Posted debit(Posting p) {
        requireLock(p.userId());
        BigDecimal amount = checkedAmount(p.amount());
        Account account = lockOwned(p.userId(), p.accountId());
        if (!account.isActive()) {
            throw closed();
        }
        if (account.isFixedDeposit()) {
            throw ApiException.rule("ACCOUNT_NOT_ELIGIBLE", "Payments can't be made from a fixed deposit.");
        }
        if (account.getBalance().compareTo(amount) < 0) {
            throw ApiException.rule("INSUFFICIENT_FUNDS", "Insufficient balance in " + account.getName() + ".");
        }
        return post(p, account, amount, Ledger.DEBIT, account.getBalance().subtract(amount));
    }

    /**
     * Puts money into an account the customer owns. A fixed deposit takes money only when it is
     * opened ({@link EntryKind#DEPOSIT_OPENING}).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Posted credit(Posting p) {
        requireLock(p.userId());
        BigDecimal amount = checkedAmount(p.amount());
        Account account = lockOwned(p.userId(), p.accountId());
        if (!account.isActive()) {
            throw closed();
        }
        if (account.isFixedDeposit() && p.kind() != EntryKind.DEPOSIT_OPENING) {
            throw ApiException.rule("ACCOUNT_NOT_ELIGIBLE", "Money can't be added to a fixed deposit.");
        }
        BigDecimal after = account.getBalance().add(amount);
        if (after.compareTo(Money.COLUMN_MAX) > 0) {
            throw ApiException.rule("BALANCE_LIMIT", "This account can't hold that much.");
        }
        return post(p, account, amount, Ledger.CREDIT, after);
    }

    private Posted post(Posting p, Account account, BigDecimal amount, String direction, BigDecimal after) {
        Instant now = now();
        account.setBalance(after, now);
        LedgerEntry entry = new LedgerEntry(Ids.newId(Ids.TRANSACTION), p.userId(), account.getId(), now, direction,
                amount, after, p.kind(), Text.fit(p.title(), Ledger.TITLE_MAX),
                Text.fit(p.subtitle(), Ledger.SUBTITLE_MAX), p.category(), p.mode(), Ledger.SUCCESS, p.reference(),
                blankToNull(Text.fit(p.note(), Ledger.NOTE_MAX)), p.relatedId(), now);
        entries.save(entry);
        return new Posted(entry, account);
    }

    /**
     * Locks an account the customer owns that can pay (open, not a fixed deposit), without
     * moving money: for checks that must come before the debit, such as "is this the account
     * the card is linked to". 404 if it isn't theirs.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Account lockPayingAccount(String userId, String accountId) {
        requireLock(userId);
        Account account = lockOwned(userId, accountId);
        if (!account.isActive()) {
            throw closed();
        }
        if (account.isFixedDeposit()) {
            throw ApiException.rule("ACCOUNT_NOT_ELIGIBLE", "Payments can't be made from a fixed deposit.");
        }
        return account;
    }

    /** Locks any account the customer owns, open or not. 404 if it isn't theirs. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Account lockAccount(String userId, String accountId) {
        requireLock(userId);
        return lockOwned(userId, accountId);
    }

    private Account lockOwned(String userId, String accountId) {
        if (!Ids.looksLike(accountId, Ids.ACCOUNT)) {
            throw ApiException.notFound("Account");
        }
        return accounts.lockByIdAndUserId(accountId, userId).orElseThrow(() -> ApiException.notFound("Account"));
    }

    private static BigDecimal checkedAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("A posting amount must be positive");
        }
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("A posting amount has at most two decimals", e);
        }
    }

    private static ApiException closed() {
        return ApiException.rule("ACCOUNT_CLOSED", "This account is closed.");
    }

    // ---------------------------------------------------------------- opening accounts

    /**
     * Opens an account with a zero balance (fund it with {@link #credit}). The number is new and
     * unique; IFSC and branch are those of the customer's primary account, or the default
     * branch. The first account a customer has becomes the primary one.
     *
     * @param termMonths     fixed deposits only, 1 to 120
     * @param maturityDate   fixed deposits only
     * @param maturityAmount fixed deposits only
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Account openAccount(String userId, String type, String name, BigDecimal interestRate, Integer termMonths,
            LocalDate maturityDate, BigDecimal maturityAmount, String nominee) {
        requireLock(userId);
        List<Account> existing = accounts.listFor(userId);
        if (existing.size() >= MAX_ACCOUNTS) {
            throw ApiException.rule("ACCOUNT_LIMIT", "You have reached the maximum number of accounts.");
        }
        Account primary = existing.stream().filter(Account::isPrimary).findFirst().orElse(null);
        String ifsc = primary == null ? DEFAULT_IFSC : primary.getIfsc();
        String branch = primary == null ? DEFAULT_BRANCH : primary.getBranch();
        Account account = newAccount(userId, type, name, ifsc, branch, Money.ZERO, interestRate, today(), nominee,
                termMonths, maturityDate, maturityAmount, existing.isEmpty());
        return accounts.save(account);
    }

    private Account newAccount(String userId, String type, String name, String ifsc, String branch,
            BigDecimal balance, BigDecimal interestRate, LocalDate openedOn, String nominee, Integer termMonths,
            LocalDate maturityDate, BigDecimal maturityAmount, boolean primary) {
        if (!TYPES.contains(type)) {
            throw new IllegalArgumentException("Unknown account type: " + type);
        }
        boolean fd = Account.FIXED_DEPOSIT.equals(type);
        if (fd != (termMonths != null) || fd != (maturityDate != null) || fd != (maturityAmount != null)) {
            throw new IllegalArgumentException("Term, maturity date and amount are for fixed deposits only, and required there");
        }
        if (termMonths != null && (termMonths < 1 || termMonths > 120)) {
            throw new IllegalArgumentException("Term must be 1 to 120 months");
        }
        if (interestRate == null || interestRate.signum() < 0 || interestRate.compareTo(BigDecimal.valueOf(100)) >= 0) {
            throw new IllegalArgumentException("Interest rate out of range");
        }
        String cleanName = Text.fit(name, NAME_MAX);
        if (cleanName == null || cleanName.isEmpty()) {
            throw new IllegalArgumentException("An account needs a name");
        }
        String cleanNominee = Text.fit(nominee, NOMINEE_MAX);
        Instant now = now();
        return new Account(Ids.newId(Ids.ACCOUNT), userId, type, cleanName, newNumber(fd), ifsc,
                Text.fit(branch, BRANCH_MAX), Money.exact(balance), interestRate.setScale(2, RoundingMode.HALF_EVEN),
                openedOn, cleanNominee == null ? "" : cleanNominee, termMonths, maturityDate,
                maturityAmount == null ? null : Money.round(maturityAmount), primary, now);
    }

    /**
     * A new 14-digit account number: "5010" for savings, salary and current, "7020" for a fixed
     * deposit, then 10 random digits. The unique index is the real guarantee; the existence
     * check just avoids a failed insert in the (1 in 10^10) case of a collision.
     */
    private String newNumber(boolean fixedDeposit) {
        String prefix = fixedDeposit ? "7020" : "5010";
        for (int i = 0; i < 8; i++) {
            String number = prefix + Ids.digits(10);
            if (!accounts.existsByNumber(number)) {
                return number;
            }
        }
        throw new IllegalStateException("Could not find a free account number");
    }

    // ---------------------------------------------------------------- demo import

    /**
     * Demo seeding only: an account with its final demo balance. The number is generated, not
     * taken from the dataset, because account numbers are unique across customers. Runs in the
     * transaction that creates the customer, so no customer lock is needed.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Account importAccount(String userId, String type, String name, String ifsc, String branch,
            BigDecimal balance, BigDecimal interestRate, LocalDate openedOn, String nominee, Integer termMonths,
            LocalDate maturityDate, BigDecimal maturityAmount, boolean primary) {
        if (balance == null || balance.signum() < 0) {
            throw new IllegalArgumentException("A demo balance can't be negative");
        }
        return accounts.save(newAccount(userId, type, name, ifsc == null ? DEFAULT_IFSC : ifsc,
                branch == null ? DEFAULT_BRANCH : branch, balance, interestRate, openedOn, nominee, termMonths,
                maturityDate, maturityAmount, primary));
    }

    /**
     * Demo seeding only: one line of history. It does not change the balance (the imported
     * balance is already final) and has no balance-after.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void importHistory(String userId, String accountId, Instant postedAt, String direction, BigDecimal amount,
            String title, String subtitle, String category, String mode, String status, String reference) {
        if (!Ledger.CREDIT.equals(direction) && !Ledger.DEBIT.equals(direction)) {
            throw new IllegalArgumentException("Unknown direction: " + direction);
        }
        if (!Ledger.CATEGORIES.contains(category) || !Ledger.MODES.contains(mode)
                || !Ledger.STATUSES.contains(status)) {
            throw new IllegalArgumentException("Unknown category, mode or status in demo history");
        }
        accounts.findByIdAndUserId(accountId, userId)
                .orElseThrow(() -> new IllegalArgumentException("Demo history for an unknown account"));
        String ref = reference == null || reference.isBlank() ? References.forMode(mode)
                : Text.fit(reference, Ledger.REFERENCE_MAX);
        entries.save(new LedgerEntry(Ids.newId(Ids.TRANSACTION), userId, accountId,
                postedAt.truncatedTo(ChronoUnit.MICROS), direction, checkedAmount(amount), null, EntryKind.SEED,
                Text.fit(title, Ledger.TITLE_MAX), Text.fit(subtitle == null ? "" : subtitle, Ledger.SUBTITLE_MAX),
                category, mode, status, ref, null, null, now()));
    }

    // ---------------------------------------------------------------- reads

    @Transactional(readOnly = true)
    public List<AccountView> accounts(String userId) {
        return accounts.listFor(userId).stream().map(AccountView::of).toList();
    }

    /** One of the customer's accounts; 404 if it isn't theirs. */
    @Transactional(readOnly = true)
    public Account account(String userId, String accountId) {
        if (!Ids.looksLike(accountId, Ids.ACCOUNT)) {
            throw ApiException.notFound("Account");
        }
        return accounts.findByIdAndUserId(accountId, userId).orElseThrow(() -> ApiException.notFound("Account"));
    }

    /** Newest first, posted at or after {@code since}, at most {@code max}. */
    @Transactional(readOnly = true)
    public List<TransactionView> recentTransactions(String userId, Instant since, int max) {
        return entries.recent(userId, since, PageRequest.of(0, Math.max(1, Math.min(max, 5000)))).stream()
                .map(TransactionView::of).toList();
    }

    /**
     * Sum of the customer's debits of one kind (and mode, if not null) since a moment, for
     * limits. Call after {@link #lockCustomer} so the total can't change before the debit.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public BigDecimal debitedSince(String userId, EntryKind kind, String mode, Instant since) {
        requireLock(userId);
        return entries.total(userId, kind, Ledger.DEBIT, mode, since);
    }

    /** As {@link #debitedSince} for credits, e.g. today's add-money total. */
    @Transactional(propagation = Propagation.MANDATORY)
    public BigDecimal creditedSince(String userId, EntryKind kind, Instant since) {
        requireLock(userId);
        return entries.total(userId, kind, Ledger.CREDIT, null, since);
    }

    /** Sum paid to one payee, card, biller or goal since a moment. */
    @Transactional(propagation = Propagation.MANDATORY)
    public BigDecimal paidToSince(String userId, String relatedId, EntryKind kind, Instant since) {
        requireLock(userId);
        return entries.totalForRelated(userId, relatedId, kind, since);
    }

    /** Money that left the bank since a moment ({@link LedgerEntryRepository#outbound}). After {@link #lockCustomer}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public BigDecimal outboundSince(String userId, Instant since) {
        requireLock(userId);
        return entries.outbound(userId, since, EntryKind.TRANSFER, EntryKind.BILL_PAYMENT);
    }

    /** What payees and billers saved at or after {@code since} have received, together. After {@link #lockCustomer}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public BigDecimal outboundToRecipientsAddedSince(String userId, Instant since) {
        requireLock(userId);
        return entries.outboundToRecipientsAddedSince(userId, since, EntryKind.TRANSFER, EntryKind.BILL_PAYMENT);
    }

    /** Midnight today in India, as an instant: the start of every daily limit. */
    public Instant startOfToday() {
        return today().atStartOfDay(IST).toInstant();
    }

    public LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), IST);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static String blankToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
