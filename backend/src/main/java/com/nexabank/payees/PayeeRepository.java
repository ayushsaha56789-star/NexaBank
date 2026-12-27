package com.nexabank.payees;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Every lookup is scoped by the owner: another customer's payee id finds nothing. */
public interface PayeeRepository extends JpaRepository<Payee, String> {

    Optional<Payee> findByIdAndUserId(String id, String userId);

    /** Favourites first, then by name. */
    @Query("select p from Payee p where p.userId = :userId order by p.favourite desc, p.name asc, p.id asc")
    List<Payee> listFor(@Param("userId") String userId);

    /** {@code accountHash} from {@link PayeeAccounts#hash}: the number itself is never stored. */
    boolean existsByUserIdAndAccountHashAndIfsc(String userId, String accountHash, String ifsc);

    long countByUserId(String userId);

    /** Payees saved at or after a moment: the add limit per new-payee window. */
    long countByUserIdAndCreatedAtGreaterThanEqual(String userId, Instant since);
}
