package com.nexabank.snapshot;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.nexabank.bills.BillerService;
import com.nexabank.bills.BillerView;
import com.nexabank.cards.CardService;
import com.nexabank.cards.CardView;
import com.nexabank.goals.GoalService;
import com.nexabank.goals.SavingsGoalView;
import com.nexabank.ledger.AccountView;
import com.nexabank.ledger.LedgerService;
import com.nexabank.ledger.TransactionView;
import com.nexabank.notifications.NotificationService;
import com.nexabank.notifications.NotificationView;
import com.nexabank.payees.PayeeService;
import com.nexabank.payees.PayeeView;
import com.nexabank.profile.ProfileService;
import com.nexabank.profile.UserProfileView;
import com.nexabank.transfers.TransferService;
import com.nexabank.transfers.UpiContactView;

/**
 * Everything the app shows after sign-in, in one read. It runs in one repeatable-read
 * transaction, so balances, transactions and the rest are from the same moment: a payment
 * landing halfway through can't show a new balance next to an old transaction list.
 */
@Service
public class SnapshotService {

    /** The app's history screens go back a year. */
    static final int HISTORY_MONTHS = 12;
    static final int HISTORY_MAX = 2000;

    private final ProfileService profiles;
    private final LedgerService ledger;
    private final PayeeService payees;
    private final CardService cards;
    private final BillerService billers;
    private final GoalService goals;
    private final TransferService transfers;
    private final NotificationService notifications;
    private final Clock clock;

    public SnapshotService(ProfileService profiles, LedgerService ledger, PayeeService payees, CardService cards,
            BillerService billers, GoalService goals, TransferService transfers, NotificationService notifications,
            Clock clock) {
        this.profiles = profiles;
        this.ledger = ledger;
        this.payees = payees;
        this.cards = cards;
        this.billers = billers;
        this.goals = goals;
        this.transfers = transfers;
        this.notifications = notifications;
        this.clock = clock;
    }

    /** The app's {@code BankSnapshot}, field for field. */
    public record Snapshot(UserProfileView profile, List<AccountView> accounts, List<TransactionView> transactions,
            List<PayeeView> payees, List<CardView> cards, List<BillerView> billers, List<SavingsGoalView> goals,
            List<UpiContactView> upiContacts, List<NotificationView> notifications, Map<String, BigDecimal> budgets) {
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 15)
    public Snapshot snapshot(String userId) {
        Instant since = ZonedDateTime.ofInstant(clock.instant(), LedgerService.IST)
                .minusMonths(HISTORY_MONTHS).toInstant();
        return new Snapshot(
                profiles.view(userId),
                ledger.accounts(userId),
                ledger.recentTransactions(userId, since, HISTORY_MAX),
                payees.list(userId),
                cards.list(userId),
                billers.list(userId),
                goals.list(userId),
                transfers.contacts(userId),
                notifications.list(userId),
                profiles.budgets(userId));
    }
}
