package com.nexabank.bills;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Every lookup is scoped by the owner: another customer's biller id finds nothing. */
public interface BillerRepository extends JpaRepository<Biller, String> {

    Optional<Biller> findByIdAndUserId(String id, String userId);

    /** Newest first, as the app puts a new biller at the top. */
    List<Biller> findByUserIdOrderByCreatedAtDescIdDesc(String userId);

    /** The customer's billers with this provider, to spot one saved twice with different spacing. */
    List<Biller> findByUserIdAndCategoryAndProvider(String userId, String category, String provider);

    long countByUserId(String userId);

    /**
     * Billers saved at or after {@code since}, for the limit on new billers a day. A biller for one
     * of the customer's own credit cards ({@link CardBillers#isFor}) doesn't count: payments to it
     * stay in the bank, and paying the card makes one.
     */
    @Query("""
            select count(b) from Biller b where b.userId = :userId and b.createdAt >= :since
              and not exists (select c.id from Card c where c.userId = :userId and c.kind = 'credit'
                and b.category = 'credit-card' and c.name = b.provider and c.last4 = b.consumerNumber)
            """)
    long countAddedSince(@Param("userId") String userId, @Param("since") Instant since);

    /** The customer's credit-card billers whose number is these four digits (a card's own biller). */
    List<Biller> findByUserIdAndCategoryAndConsumerNumber(String userId, String category, String consumerNumber);

    /** For a payment: the bill must not be paid twice at once. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Biller b where b.id = :id and b.userId = :userId")
    Optional<Biller> lockByIdAndUserId(@Param("id") String id, @Param("userId") String userId);
}
