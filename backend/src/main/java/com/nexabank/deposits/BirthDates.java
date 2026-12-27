package com.nexabank.deposits;

import java.time.LocalDate;
import java.util.Optional;

/** A customer's date of birth from their KYC profile, for the senior-citizen rate. */
@FunctionalInterface
public interface BirthDates {

    /** Empty if the customer has no profile or no date of birth on it. */
    Optional<LocalDate> of(String userId);
}
