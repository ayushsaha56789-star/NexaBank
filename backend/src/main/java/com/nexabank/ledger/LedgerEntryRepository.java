package com.nexabank.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, String> {

    /** Newest first. */
    @Query("select t from LedgerEntry t where t.userId = :userId and t.postedAt >= :since order by t.postedAt desc, t.id desc")
    List<LedgerEntry> recent(@Param("userId") String userId, @Param("since") Instant since, Pageable page);

    /** Total of one kind of debit in one mode since a moment, e.g. today's UPI transfers. */
    @Query("""
            select coalesce(sum(t.amount), 0) from LedgerEntry t
            where t.userId = :userId and t.kind = :kind and t.direction = :direction and t.postedAt >= :since
              and (:mode is null or t.mode = :mode)
            """)
    BigDecimal total(@Param("userId") String userId, @Param("kind") EntryKind kind,
            @Param("direction") String direction, @Param("mode") String mode, @Param("since") Instant since);

    /** Total paid to one payee (or card, biller, goal) since a moment. */
    @Query("""
            select coalesce(sum(t.amount), 0) from LedgerEntry t
            where t.userId = :userId and t.relatedId = :relatedId and t.kind = :kind and t.postedAt >= :since
            """)
    BigDecimal totalForRelated(@Param("userId") String userId, @Param("relatedId") String relatedId,
            @Param("kind") EntryKind kind, @Param("since") Instant since);

    /**
     * Money that left the bank since a moment: every transfer, and every bill payment except
     * one to the customer's own NexaBank credit card (that money stays in the bank).
     */
    @Query("""
            select coalesce(sum(t.amount), 0) from LedgerEntry t
            where t.userId = :userId and t.direction = 'debit' and t.postedAt >= :since
              and (t.kind = :transfer or (t.kind = :bill and not exists (
                    select b.id from Biller b, Card c
                    where b.id = t.relatedId and b.category = 'credit-card' and c.userId = t.userId
                      and c.kind = 'credit' and c.name = b.provider and c.last4 = b.consumerNumber)))
            """)
    BigDecimal outbound(@Param("userId") String userId, @Param("since") Instant since,
            @Param("transfer") EntryKind transfer, @Param("bill") EntryKind bill);

    /**
     * As {@link #outbound}, counting only payments to payees and billers saved at or after
     * {@code since}: what new recipients have received, all of them together.
     */
    @Query("""
            select coalesce(sum(t.amount), 0) from LedgerEntry t
            where t.userId = :userId and t.direction = 'debit' and t.postedAt >= :since
              and ((t.kind = :transfer and t.relatedId in (
                      select p.id from Payee p where p.userId = :userId and p.createdAt >= :since))
                or (t.kind = :bill and t.relatedId in (
                      select b.id from Biller b where b.userId = :userId and b.createdAt >= :since
                        and not exists (select c.id from Card c where c.userId = :userId and c.kind = 'credit'
                          and b.category = 'credit-card' and c.name = b.provider and c.last4 = b.consumerNumber))))
            """)
    BigDecimal outboundToRecipientsAddedSince(@Param("userId") String userId, @Param("since") Instant since,
            @Param("transfer") EntryKind transfer, @Param("bill") EntryKind bill);
}
