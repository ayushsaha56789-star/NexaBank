package com.nexabank.transfers;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UpiContactRepository extends JpaRepository<UpiContact, String> {

    Optional<UpiContact> findByUserIdAndUpiId(String userId, String upiId);

    /** Most recently paid first; never-paid (seeded) contacts last, oldest first. */
    @Query("""
            select c from UpiContact c where c.userId = :userId
            order by case when c.lastPaid is null then 1 else 0 end, c.lastPaid desc, c.createdAt asc, c.id asc
            """)
    List<UpiContact> listFor(@Param("userId") String userId);

    long countByUserId(String userId);
}
