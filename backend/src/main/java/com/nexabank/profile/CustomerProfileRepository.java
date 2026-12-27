package com.nexabank.profile;

import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerProfileRepository extends JpaRepository<CustomerProfile, String> {

    boolean existsByCustomerId(String customerId);

    boolean existsByUpiHandle(String upiHandle);
}
