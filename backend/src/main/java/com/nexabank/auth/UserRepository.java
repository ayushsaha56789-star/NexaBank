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

    /**
     * Staff search. {@code email} and {@code phone} (stored forms) match whole values only, so a
     * search can't list customers by a fragment of their contact details; {@code namePattern}
     * is a LIKE pattern on the full name. Pass null for a part that doesn't apply.
     */
    @Query("""
            select u from User u
            where u.email = :email or u.phone = :phone or u.id = :id
               or lower(concat(u.firstName, ' ', u.lastName)) like :name
            order by u.createdAt desc
            """)
    List<User> search(@Param("email") String email, @Param("phone") String phone, @Param("id") String id,
            @Param("name") String namePattern, Pageable page);
}
