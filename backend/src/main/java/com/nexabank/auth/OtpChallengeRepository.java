package com.nexabank.auth;

import java.time.Instant;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OtpChallengeRepository extends JpaRepository<OtpChallenge, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from OtpChallenge c where c.id = :id")
    Optional<OtpChallenge> lockById(@Param("id") String id);

    /** Codes sent to one address recently, for the per-address sending cap. */
    @Query("select coalesce(sum(c.sendCount), 0) from OtpChallenge c where c.email = :email and c.createdAt > :since")
    long countSendsSince(@Param("email") String email, @Param("since") Instant since);

    @Modifying
    @Query("delete from OtpChallenge c where c.expiresAt < :before")
    int deleteExpired(@Param("before") Instant before);
}
