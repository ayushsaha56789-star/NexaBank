package com.nexabank.cards;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Every lookup is scoped by the owner: another customer's card id finds nothing. */
public interface CardRepository extends JpaRepository<Card, String> {

    Optional<Card> findByIdAndUserId(String id, String userId);

    /** The customer's cards in the order they were issued, as the app lists them. */
    List<Card> findByUserIdOrderByCreatedAtAscIdAsc(String userId);

    /** For a change to what is owed, the points or the limits. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Card c where c.id = :id and c.userId = :userId")
    Optional<Card> lockByIdAndUserId(@Param("id") String id, @Param("userId") String userId);

    /**
     * The customer's own credit cards ending in these digits, for a card's biller on the Bills page.
     * A blocked card is included: it still owes until its replacement takes over.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Card c where c.userId = :userId and c.kind = 'credit' and c.last4 = :last4")
    List<Card> lockCreditCardsEndingIn(@Param("userId") String userId, @Param("last4") String last4);
}
