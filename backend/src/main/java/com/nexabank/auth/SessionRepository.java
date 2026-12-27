package com.nexabank.auth;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SessionRepository extends JpaRepository<UserSession, String> {

    Optional<UserSession> findByIdAndUserId(String id, String userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from UserSession s where s.id = :id")
    Optional<UserSession> lockById(@Param("id") String id);

    /** Live sessions, newest first. */
    @Query("""
            select s from UserSession s
            where s.userId = :userId and s.revokedAt is null and s.idleExpiresAt > :now and s.expiresAt > :now
            order by s.createdAt desc
            """)
    List<UserSession> findLive(@Param("userId") String userId, @Param("now") Instant now);

    /**
     * Marks activity, at most once a minute per session (the caller checks lastSeenAt first).
     * {@code idleExpiresAt} is already capped at the session's absolute expiry by the caller.
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update UserSession s set s.lastSeenAt = :now, s.idleExpiresAt = :idle
            where s.id = :id and s.revokedAt is null
            """)
    int touch(@Param("id") String id, @Param("now") Instant now, @Param("idle") Instant idleExpiresAt);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update UserSession s set s.revokedAt = :now, s.revokeReason = :reason
            where s.userId = :userId and s.revokedAt is null and s.id <> :keep
            """)
    int revokeAllExcept(@Param("userId") String userId, @Param("keep") String keepSessionId,
            @Param("reason") String reason, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update UserSession s set s.revokedAt = :now, s.revokeReason = :reason
            where s.userId = :userId and s.revokedAt is null
            """)
    int revokeAll(@Param("userId") String userId, @Param("reason") String reason, @Param("now") Instant now);
}
