package com.nexabank.deposits;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reads {@code customer_profiles.dob}. A plain query rather than the profile entity, so a deposit
 * needs nothing from the profile package but this one column. Runs on the caller's connection,
 * inside its transaction.
 */
@Component
class JdbcBirthDates implements BirthDates {

    private final JdbcClient jdbc;

    JdbcBirthDates(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public Optional<LocalDate> of(String userId) {
        return jdbc.sql("SELECT dob FROM customer_profiles WHERE user_id = :userId")
                .param("userId", userId)
                .query(LocalDate.class)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .findFirst();
    }
}
