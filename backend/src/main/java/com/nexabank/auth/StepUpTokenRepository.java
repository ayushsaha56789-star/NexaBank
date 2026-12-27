package com.nexabank.auth;

import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StepUpTokenRepository extends JpaRepository<StepUpToken, String> {

    /**
     * Uses a token in one atomic statement: it must match the user, the session and the purpose,
     * be unused and unexpired. Returns 1 if it was consumed now, 0 otherwise, so two requests
     * racing with the same token can't both pass.
     */
    @Modifying
    @Query("""
            update StepUpToken t set t.usedAt = :now
            where t.tokenHash = :hash and t.userId = :userId and t.sessionId = :sessionId
              and t.purpose = :purpose and t.usedAt is null and t.expiresAt > :now
            """)
    int consume(@Param("hash") String tokenHash, @Param("userId") String userId,
            @Param("sessionId") String sessionId, @Param("purpose") String purpose, @Param("now") Instant now);

    @Modifying
    @Query("delete from StepUpToken t where t.expiresAt < :before")
    int deleteExpired(@Param("before") Instant before);
}
