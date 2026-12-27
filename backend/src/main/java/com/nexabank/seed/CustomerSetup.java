package com.nexabank.seed;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.nexabank.auth.CustomerProvisioner;
import com.nexabank.auth.User;
import com.nexabank.common.Ids;
import com.nexabank.config.NexaProperties;
import com.nexabank.ledger.Account;
import com.nexabank.ledger.LedgerService;
import com.nexabank.payees.Payee;
import com.nexabank.payees.PayeeAccounts;
import com.nexabank.payees.PayeeRepository;
import com.nexabank.profile.CustomerProfile;
import com.nexabank.profile.ProfileService;
import com.nexabank.transfers.UpiContact;
import com.nexabank.transfers.UpiContactRepository;

/**
 * Sets up a new customer's banking records, inside the transaction that created the user.
 *
 * <ul>
 * <li>Normally: a profile with KYC pending (Classic tier) and one savings account with a zero
 * balance. Money arrives only by a real credit.
 * <li>Demo mode ({@code nexa.demo.enabled}): the demo dataset under the customer's own name, as
 * the app's mock mode shows it: three accounts with their balances, a year of history, payees,
 * UPI contacts, budgets, then each module's {@link DemoSeedContributor} (cards, billers, goals,
 * notifications). Account and card numbers are fresh, never the dataset's.
 * </ul>
 *
 * No MPIN is set here: the customer sets one with their password the first time a payment asks
 * for it. Only the demo customer made by {@link DemoBootstrap} gets the configured demo MPIN.
 */
@Component
public class CustomerSetup implements CustomerProvisioner {

    private static final Logger log = LoggerFactory.getLogger(CustomerSetup.class);

    static final String FIRST_ACCOUNT_NAME = "NexaOne Savings";
    static final BigDecimal SAVINGS_RATE = new BigDecimal("3.50");
    static final long SEEDED_PAYEE_AGE_DAYS = 180;

    private final ProfileService profiles;
    private final LedgerService ledger;
    private final PayeeRepository payees;
    private final PayeeAccounts payeeAccounts;
    private final UpiContactRepository upiContacts;
    private final List<DemoSeedContributor> contributors;
    private final boolean demo;
    private final Clock clock;

    public CustomerSetup(ProfileService profiles, LedgerService ledger, PayeeRepository payees,
            PayeeAccounts payeeAccounts, UpiContactRepository upiContacts, List<DemoSeedContributor> contributors,
            NexaProperties props, Clock clock) {
        this.profiles = profiles;
        this.ledger = ledger;
        this.payees = payees;
        this.payeeAccounts = payeeAccounts;
        this.upiContacts = upiContacts;
        this.contributors = contributors.stream().sorted(Comparator.comparingInt(DemoSeedContributor::order)).toList();
        this.demo = props.demo().enabled();
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void provision(User user, Instant now) {
        if (demo) {
            seedDemo(user, now);
        } else {
            openFirstAccount(user);
        }
    }

    private void openFirstAccount(User user) {
        String userId = user.getId();
        profiles.create(userId, null, null, "", "", DemoDataset.upiHandle(user.getFirstName()),
                CustomerProfile.KYC_PENDING, CustomerProfile.TIER_CLASSIC, ledger.today());
        ledger.lockCustomer(userId);
        ledger.openAccount(userId, "savings", FIRST_ACCOUNT_NAME, SAVINGS_RATE, null, null, null, null);
    }

    private void seedDemo(User user, Instant now) {
        String userId = user.getId();
        DemoDataset data = DemoDataset.create(clock, user.getFirstName(), user.getLastName());
        SeedProfile p = data.profile();
        profiles.create(userId, p.dob(), p.pan(), p.address(), p.city(), p.upiHandle(), p.kycStatus(), p.tier(),
                p.memberSince());

        Map<String, String> accountIds = new HashMap<>();
        for (SeedAccount a : data.accounts()) {
            Integer term = a.maturityDate() == null ? null
                    : (int) Math.max(1, ChronoUnit.MONTHS.between(a.openedOn(), a.maturityDate()));
            Account account = ledger.importAccount(userId, a.type(), a.name(), a.ifsc(), a.branch(), a.balance(),
                    a.interestRate(), a.openedOn(), a.nominee(), term, a.maturityDate(), a.maturityAmount(),
                    a.primary());
            accountIds.put(a.key(), account.getId());
        }
        for (SeedTransaction t : data.transactions()) {
            String accountId = accountIds.get(t.accountKey());
            if (accountId == null) {
                throw new IllegalStateException("Demo history references an unknown account: " + t.accountKey());
            }
            ledger.importHistory(userId, accountId, t.date(), t.type(), t.amount(), t.title(), t.subtitle(),
                    t.category(), t.mode(), t.status(), t.reference());
        }
        // The demo's payees are long-standing (the history pays them for months), so they are
        // dated before the new-payee window; payees the customer adds are still capped.
        Instant payeesAdded = now.minus(SEEDED_PAYEE_AGE_DAYS, ChronoUnit.DAYS);
        for (SeedPayee s : data.payees()) {
            String payeeId = Ids.newId(Ids.PAYEE);
            payees.save(new Payee(payeeId, userId, s.name(), s.nickname(), s.bank(),
                    payeeAccounts.seal(payeeId, userId, s.accountNumber()), s.ifsc(), s.upiId(), s.favourite(),
                    s.lastPaid(), payeesAdded));
        }
        List<SeedUpiContact> contacts = data.upiContacts();
        for (int i = 0; i < contacts.size(); i++) {
            SeedUpiContact c = contacts.get(i);
            // Most recent first, as the dataset lists them.
            Instant lastPaid = now.minus(i + 1L, ChronoUnit.HOURS);
            upiContacts.save(new UpiContact(Ids.newId(Ids.UPI_CONTACT), userId, c.name(), c.upiId(),
                    Math.floorMod(c.hue(), 360), lastPaid, now));
        }
        profiles.importBudgets(userId, data.budgets());

        SeedContext ctx = new SeedContext(userId, data, accountIds, clock);
        for (DemoSeedContributor c : contributors) {
            c.seed(ctx);
        }
        log.info("Demo data written for {}: {} accounts, {} transactions, {} contributors", userId,
                data.accounts().size(), data.transactions().size(), contributors.size());
    }
}
