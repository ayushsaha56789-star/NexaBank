package com.nexabank.seed;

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
import com.nexabank.auth.CustomerProvisioner;
import com.nexabank.auth.Emails;
import com.nexabank.auth.Phones;
import com.nexabank.auth.Role;
import com.nexabank.auth.User;
import com.nexabank.auth.UserRepository;
import com.nexabank.common.Masking;
import com.nexabank.config.NexaProperties;
import com.nexabank.security.PasswordHasher;

/**
 * Demo mode only: creates the demo customer ({@code nexa.demo.email}) at startup if it doesn't
 * exist yet, with the demo data, {@code nexa.demo.password} and, if configured, the demo MPIN. The
 * demo email also gets the fixed demo OTP ({@link com.nexabank.auth.OtpCodes}), so the app's
 * "Use demo" button signs straight in.
 *
 * <p>An existing demo customer is left as it is (its password, MPIN and data are not reset).
 */
@Component
public class DemoBootstrap {

    private static final Logger log = LoggerFactory.getLogger(DemoBootstrap.class);

    private final NexaProperties.Demo demo;
    private final UserRepository users;
    private final PasswordHasher hasher;
    private final CustomerProvisioner provisioner;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    public DemoBootstrap(NexaProperties props, UserRepository users, PasswordHasher hasher,
            CustomerProvisioner provisioner, AuditService audit, PlatformTransactionManager txManager, Clock clock) {
        this.demo = props.demo();
        this.users = users;
        this.hasher = hasher;
        this.provisioner = provisioner;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setTimeout(60);
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void createDemoCustomer() {
        if (!demo.enabled()) {
            return;
        }
        String email = Emails.normalize(demo.email());
        if (email == null) {
            log.warn("Demo mode is on but nexa.demo.email is not a valid email: no demo customer created");
            return;
        }
        if (demo.password() == null || demo.password().isBlank()) {
            log.warn("Demo mode is on but nexa.demo.password is empty: no demo customer created");
            return;
        }
        if (users.existsByEmail(email)) {
            return;
        }
        String mpin = demo.mpin() != null && demo.mpin().matches("[0-9]{4,6}") ? demo.mpin() : null;
        String passwordHash = hasher.hash(demo.password());
        try {
            tx.executeWithoutResult(status -> {
                if (users.existsByEmail(email)) {
                    return;
                }
                Instant now = clock.instant();
                SeedProfile p = DemoDataset.create(clock, DemoDataset.DEMO_FIRST_NAME, DemoDataset.DEMO_LAST_NAME)
                        .profile();
                User u = users.saveAndFlush(new User(email, Phones.require("phone", p.phone()), p.firstName(),
                        p.lastName(), passwordHash, EnumSet.of(Role.CUSTOMER), now));
                provisioner.provision(u, now);
                if (mpin != null) {
                    u.setMpinHash(hasher.hashMpin(u.getId(), mpin), now);
                }
                audit.recordAs(AuditActions.DEMO_CUSTOMER_CREATED, AuditService.SUCCESS, null, u.getId(), null,
                        "demo customer created at startup");
            });
            log.warn("DEMO MODE: created the demo customer {} with the configured demo password{}.",
                    Masking.email(email), mpin == null ? "" : " and MPIN");
        } catch (DataIntegrityViolationException e) {
            log.info("Demo customer {} was created by another instance", Masking.email(email));
        }
    }
}
