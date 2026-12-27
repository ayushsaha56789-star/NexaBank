package com.nexabank.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.nexabank.bills.BillQuotes;
import com.nexabank.bills.Biller;
import com.nexabank.bills.BillerRepository;
import com.nexabank.bills.BillerSeedContributor;
import com.nexabank.cards.Card;
import com.nexabank.cards.CardFixtures;
import com.nexabank.cards.CardNumbers;
import com.nexabank.cards.CardRepository;
import com.nexabank.cards.CardRules;
import com.nexabank.cards.CardSeedContributor;
import com.nexabank.goals.GoalSeedContributor;
import com.nexabank.goals.SavingsGoal;
import com.nexabank.goals.SavingsGoalRepository;
import com.nexabank.notifications.Notification;
import com.nexabank.notifications.NotificationRepository;
import com.nexabank.notifications.NotificationRules;
import com.nexabank.notifications.NotificationSeedContributor;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Runs the card, biller, goal and notification contributors on the real demo dataset and checks
 * every row against what the schema's columns and CHECK constraints accept, and the app's rules.
 */
class DemoContributorsTest {

    private static final Instant NOW = Instant.parse("2026-12-27T06:30:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String USER = "usr_aaaaaaaaaaaaaaaaaaaa";
    private static final Map<String, String> ACCOUNTS = Map.of(
            "acc-sav", "acc_savsavsavsavsavsavsav", "acc-sal", "acc_salsalsalsalsalsalsal", "acc-fd", "acc_fdfdfdfdfdfdfdfdfdfd");

    private final DemoDataset dataset = DemoDataset.create(CLOCK, "Aarav", "Sharma");
    private final SeedContext ctx = new SeedContext(USER, dataset, ACCOUNTS, CLOCK);

    @Test
    void cardsAreIssuedAsTheDatasetHasThem() {
        CardRepository repo = mock(CardRepository.class);
        List<Card> saved = capture(repo);
        CardSeedContributor contributor = new CardSeedContributor(repo, CardFixtures.PANS);
        assertEquals(100, contributor.order());
        contributor.seed(ctx);

        assertEquals(dataset.cards().size(), saved.size());
        Set<String> pans = new HashSet<>();
        for (int i = 0; i < saved.size(); i++) {
            Card c = saved.get(i);
            SeedCard s = dataset.cards().get(i);
            assertEquals(USER, c.getUserId());
            assertTrue(CardNumbers.isLuhnValid(CardFixtures.pan(c)), CardFixtures.pan(c));
            assertEquals(s.network(), CardNumbers.networkOf(CardFixtures.pan(c)));
            assertEquals(s.last4(), c.getLast4());
            assertTrue(pans.add(CardFixtures.pan(c)));
            assertTrue(Set.of("credit", "debit", "virtual").contains(c.getKind()));
            assertTrue(Set.of("aurora", "obsidian", "mint").contains(c.getTheme()));
            assertTrue(c.getExpiry().matches("(0[1-9]|1[0-2])/\\d\\d"), c.getExpiry());
            assertTrue(c.getName().length() <= 60 && c.getHolder().length() <= 80);
            assertTrue(c.getUsed().signum() >= 0 && c.getDailyLimit().signum() >= 0 && c.getCreditLimit().signum() >= 0);
            assertEquals(s.frozen(), c.isFrozen());
            assertEquals(new CardRules.Controls(s.online(), s.international(), s.contactless(), s.atm()), c.controls());
            assertEquals(s.used().setScale(2), c.getUsed());
            assertEquals(s.rewardPoints(), c.getRewardPoints());
            assertEquals(s.linkedAccountKey() == null ? null : ACCOUNTS.get(s.linkedAccountKey()), c.getLinkedAccountId());
            assertEquals(java.util.Optional.empty(),
                    CardRules.dailyLimitProblem(c.getKind(), c.getCreditLimit(), c.getDailyLimit()), c.getName());
            assertEquals(Card.ACTIVE, c.getStatus());
        }
        assertSorted(saved, Card::getCreatedAt, Comparator.naturalOrder());
        assertTrue(saved.stream().allMatch(c -> c.getCreatedAt().isBefore(NOW)));
    }

    @Test
    void billersAreSavedNewestFirst() {
        BillerRepository repo = mock(BillerRepository.class);
        List<Biller> saved = capture(repo);
        new BillerSeedContributor(repo).seed(ctx);

        assertEquals(dataset.billers().size(), saved.size());
        Set<String> unique = new HashSet<>();
        for (Biller b : saved) {
            assertEquals(USER, b.getUserId());
            assertEquals(java.util.Optional.empty(), BillQuotes.providerProblem(b.getCategory(), b.getProvider()), b.getProvider());
            assertEquals(java.util.Optional.empty(), BillQuotes.consumerProblem(b.getCategory(), b.getConsumerNumber()),
                    b.getConsumerNumber());
            assertEquals(java.util.Optional.empty(), BillQuotes.nicknameProblem(b.getNickname()), b.getNickname());
            assertTrue(b.getConsumerNumber().length() <= 40 && b.getProvider().length() <= 80);
            assertTrue(Set.of(Biller.DUE, Biller.OVERDUE, Biller.PAID).contains(b.getStatus()));
            assertTrue(b.getAmountDue().signum() >= 0);
            assertTrue(unique.add(b.getCategory() + "|" + b.getProvider() + "|" + b.getConsumerNumber()), "unique key");
        }
        assertSorted(saved, Biller::getCreatedAt, Comparator.reverseOrder());
    }

    @Test
    void goalsKeepWhatIsAlreadySaved() {
        SavingsGoalRepository repo = mock(SavingsGoalRepository.class);
        List<SavingsGoal> saved = capture(repo);
        new GoalSeedContributor(repo).seed(ctx);

        assertEquals(dataset.goals().size(), saved.size());
        for (int i = 0; i < saved.size(); i++) {
            SavingsGoal g = saved.get(i);
            SeedGoal s = dataset.goals().get(i);
            assertEquals(USER, g.getUserId());
            assertEquals(s.saved().setScale(2), g.getSaved());
            assertTrue(Set.of("violet", "mint", "sunset", "ocean", "gold").contains(g.getTheme()));
            assertTrue(g.getTarget().signum() > 0 && g.getSaved().signum() >= 0 && g.getMonthly().signum() >= 0);
            assertTrue(g.getName().length() <= 60 && g.getIcon().length() <= 30);
        }
        assertSorted(saved, SavingsGoal::getCreatedAt, Comparator.naturalOrder());
    }

    @Test
    void notificationsKeepTheirTimesAndReadState() {
        NotificationRepository repo = mock(NotificationRepository.class);
        List<Notification> saved = capture(repo);
        new NotificationSeedContributor(repo).seed(ctx);

        assertEquals(dataset.notifications().size(), saved.size());
        for (int i = 0; i < saved.size(); i++) {
            Notification n = saved.get(i);
            SeedNotification s = dataset.notifications().get(i);
            assertTrue(NotificationRules.KINDS.contains(n.getKind()));
            assertEquals(s.title(), n.getTitle(), "no demo title is cut");
            assertEquals(s.body(), n.getBody(), "no demo body is cut");
            assertEquals(s.link(), n.getLink(), "every demo link is an in-app route");
            assertEquals(s.time(), n.getCreatedAt());
            assertEquals(s.read(), n.isRead());
        }
    }

    @Test
    void contributorsRunInTheSuggestedOrder() {
        List<DemoSeedContributor> all = new ArrayList<>(List.of(
                new NotificationSeedContributor(mock(NotificationRepository.class)),
                new GoalSeedContributor(mock(SavingsGoalRepository.class)),
                new CardSeedContributor(mock(CardRepository.class), CardFixtures.PANS),
                new BillerSeedContributor(mock(BillerRepository.class))));
        all.sort(Comparator.comparingInt(DemoSeedContributor::order));
        assertEquals(List.of(100, 200, 300, 900), all.stream().map(DemoSeedContributor::order).toList());
    }

    private static <T> List<T> capture(JpaRepository<T, String> repo) {
        List<T> saved = new ArrayList<>();
        when(repo.save(any())).thenAnswer(inv -> {
            T entity = inv.getArgument(0);
            saved.add(entity);
            return entity;
        });
        return saved;
    }

    private static <T> void assertSorted(List<T> rows, Function<T, Instant> key, Comparator<Instant> order) {
        for (int i = 1; i < rows.size(); i++) {
            assertTrue(order.compare(key.apply(rows.get(i - 1)), key.apply(rows.get(i))) < 0, "row " + i + " out of order");
        }
    }
}
