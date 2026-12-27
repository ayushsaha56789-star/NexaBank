package com.nexabank.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.auth.Emails;
import com.nexabank.auth.Names;
import com.nexabank.auth.Phones;
import com.nexabank.auth.Role;
import com.nexabank.auth.User;
import com.nexabank.auth.UserRepository;
import com.nexabank.common.ApiException;
import com.nexabank.common.Masking;
import com.nexabank.config.NexaProperties;
import com.nexabank.security.PasswordHasher;
import com.nexabank.security.PasswordPolicy;

/**
 * Creates the first bank administrator from {@code NEXA_ADMIN_*} at startup, once: if the email
 * already has an account, nothing happens, and an existing customer is never promoted (that
 * would let anyone who registers the address first become an admin).
 *
 * <p>The password must pass the normal password policy. Remove {@code NEXA_ADMIN_PASSWORD} from
 * the environment once the admin has signed in and changed it.
 */
@Component
public class AdminBootstrap {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final NexaProperties.AdminBootstrap cfg;
    private final UserRepository users;
    private final PasswordHasher hasher;
    private final PasswordPolicy policy;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    public AdminBootstrap(NexaProperties props, UserRepository users, PasswordHasher hasher, PasswordPolicy policy,
            AuditService audit, PlatformTransactionManager txManager, Clock clock) {
        this.cfg = props.adminBootstrap();
        this.users = users;
        this.hasher = hasher;
        this.policy = policy;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void createAdmin() {
        if (cfg == null || cfg.email() == null || cfg.email().isBlank()) {
            return;
        }
        String email;
        String phone;
        String first;
        String last;
        try {
            email = Emails.require("email", cfg.email());
            phone = Phones.require("phone", cfg.phone());
            first = Names.require("firstName", cfg.firstName(), "first name");
            last = Names.optional("lastName", cfg.lastName(), "last name");
        } catch (ApiException e) {
            throw new IllegalStateException("NEXA_ADMIN_* is invalid: " + e.getMessage());
        }
        if (users.existsByEmail(email)) {
            users.findByEmail(email).filter(u -> !u.hasRole(Role.ADMIN)).ifPresent(u -> log.warn(
                    "NEXA_ADMIN_EMAIL {} belongs to an existing non-admin account; it was not promoted",
                    Masking.email(email)));
            return;
        }
        String password = cfg.password();
        if (password == null || password.isEmpty()) {
            throw new IllegalStateException("NEXA_ADMIN_EMAIL is set but NEXA_ADMIN_PASSWORD is empty");
        }
        try {
            policy.check("password", password, email, first, last);
        } catch (ApiException e) {
            throw new IllegalStateException("NEXA_ADMIN_PASSWORD is too weak: " + e.getMessage());
        }
        String hash = hasher.hash(password);
        try {
            tx.executeWithoutResult(status -> {
                if (users.existsByEmail(email)) {
                    return;
                }
                Instant now = clock.instant();
                User admin = users.saveAndFlush(new User(email, phone, first, last, hash, EnumSet.of(Role.ADMIN), now));
                audit.recordAs(AuditActions.ADMIN_BOOTSTRAP, AuditService.SUCCESS, null, admin.getId(), null,
                        "administrator created from configuration");
            });
            log.warn("Created administrator {} from NEXA_ADMIN_*. Sign in, change the password, then remove "
                    + "NEXA_ADMIN_PASSWORD from the environment.", Masking.email(email));
        } catch (DataIntegrityViolationException e) {
            log.info("Administrator {} was created by another instance", Masking.email(email));
        }
    }
}
