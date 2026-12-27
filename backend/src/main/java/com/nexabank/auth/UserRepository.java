package com.nexabank.auth;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, String> {

    /** {@code email} must already be normalized ({@link Emails#normalize}). */
    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    /** SELECT ... FOR UPDATE: serializes counter, lock and balance changes for one user. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> lockById(@Param("id") String id);

    @Query("""
            select u from User u
            where lower(u.email) like :q or lower(u.firstName) like :q or lower(u.lastName) like :q
               or u.phone like :q or u.id = :exact
            order by u.createdAt desc
            """)
    List<User> search(@Param("q") String likePattern, @Param("exact") String exact, Pageable page);
}
