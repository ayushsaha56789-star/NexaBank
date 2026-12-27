package com.nexabank.goals;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Every lookup is scoped by the owner: another customer's goal id finds nothing. */
public interface SavingsGoalRepository extends JpaRepository<SavingsGoal, String> {

    Optional<SavingsGoal> findByIdAndUserId(String id, String userId);

    /** Oldest first, as the app adds a new goal at the end. */
    List<SavingsGoal> findByUserIdOrderByCreatedAtAscIdAsc(String userId);

    long countByUserId(String userId);

    /** For funding or deleting a goal: what is saved must not change underneath. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from SavingsGoal g where g.id = :id and g.userId = :userId")
    Optional<SavingsGoal> lockByIdAndUserId(@Param("id") String id, @Param("userId") String userId);
}
