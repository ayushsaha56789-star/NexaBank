package com.nexabank.ledger;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Every lookup is scoped by the owner: another customer's account id finds nothing. */
public interface AccountRepository extends JpaRepository<Account, String> {

    Optional<Account> findByIdAndUserId(String id, String userId);

    /** Primary first, then in the order they were opened, as the app lists them. */
    @Query("select a from Account a where a.userId = :userId order by a.primary desc, a.openedOn asc, a.createdAt asc")
    List<Account> listFor(@Param("userId") String userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id and a.userId = :userId")
    Optional<Account> lockByIdAndUserId(@Param("id") String id, @Param("userId") String userId);

    boolean existsByNumber(String number);

    long countByUserId(String userId);
}
