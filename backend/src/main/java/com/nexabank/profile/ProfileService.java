package com.nexabank.profile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.auth.AuthErrors;
import com.nexabank.auth.User;
import com.nexabank.auth.UserRepository;
import com.nexabank.common.ApiException;
import com.nexabank.common.Ids;
import com.nexabank.common.Masking;
import com.nexabank.common.Text;
import com.nexabank.ledger.Ledger;
import com.nexabank.security.CryptoService;

/** The customer profile (KYC details, address, UPI handle) and monthly budgets. */
@Service
public class ProfileService {

    private static final int ADDRESS_MAX = 200;
    private static final int CITY_MAX = 100;
    private static final BigDecimal BUDGET_MAX = new BigDecimal("10000000.00");
    private static final Pattern PAN = Pattern.compile("^[A-Z]{5}[0-9]{4}[A-Z]$");

    private final CustomerProfileRepository profiles;
    private final UserRepository users;
    private final CryptoService crypto;
    private final AuditService audit;
    private final JdbcClient jdbc;
    private final Clock clock;

    public ProfileService(CustomerProfileRepository profiles, UserRepository users, CryptoService crypto,
            AuditService audit, DataSource dataSource, Clock clock) {
        this.profiles = profiles;
        this.users = users;
        this.crypto = crypto;
        this.audit = audit;
        this.jdbc = JdbcClient.create(dataSource);
        this.clock = clock;
    }

    public record AddressChange(String address, String city) {
    }

    // ---------------------------------------------------------------- reads

    @Transactional(readOnly = true)
    public UserProfileView view(String userId) {
        User user = users.findById(userId).orElseThrow(AuthErrors::sessionExpired);
        CustomerProfile p = profiles.findById(userId).orElseThrow(() -> ApiException.notFound("Profile"));
        return view(user, p);
    }

    private UserProfileView view(User user, CustomerProfile p) {
        String pan = p.getPanEncrypted() == null ? null
                : Masking.pan(crypto.decrypt(p.getPanEncrypted(), CustomerProfile.panContext(p.getUserId())));
        return new UserProfileView(user.getId(), p.getCustomerId(), user.getFirstName(), user.getLastName(),
                user.getEmail(), Masking.phone(user.getPhone()), p.getDob(), pan, p.getAddress(), p.getCity(),
                p.getUpiHandle(), p.getKycStatus(), p.getMemberSince(), p.getTier());
    }

    /** Category to monthly budget; categories without a budget are absent. */
    @Transactional(readOnly = true)
    public Map<String, BigDecimal> budgets(String userId) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        jdbc.sql("SELECT category, amount FROM budgets WHERE user_id = :userId ORDER BY category")
                .param("userId", userId)
                .query((rs, n) -> Map.entry(rs.getString("category"), rs.getBigDecimal("amount")))
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    // ---------------------------------------------------------------- changes

    /** Address and city only: name, PAN, date of birth and KYC change through KYC, never here. */
    @Transactional
    public UserProfileView changeAddress(String userId, AddressChange req) {
        String address = Text.require("address", req.address(), ADDRESS_MAX, "Address");
        String city = Text.require("city", req.city(), CITY_MAX, "City");
        User user = users.findById(userId).orElseThrow(AuthErrors::sessionExpired);
        CustomerProfile p = profiles.findById(userId).orElseThrow(() -> ApiException.notFound("Profile"));
        p.changeAddress(address, city, now());
        audit.record(AuditActions.PROFILE_UPDATE, AuditService.SUCCESS, userId, "fields=address,city");
        return view(user, p);
    }

    /**
     * Replaces all budgets. Keys are categories; a missing category has no budget. Amounts are
     * 0 to ₹1 crore with at most two decimals.
     */
    @Transactional
    public void replaceBudgets(String userId, Map<String, BigDecimal> raw) {
        if (raw == null) {
            throw ApiException.badRequest("INVALID_REQUEST", "Send the budgets as an object.");
        }
        Map<String, BigDecimal> clean = new LinkedHashMap<>();
        for (Map.Entry<String, BigDecimal> e : raw.entrySet()) {
            String category = e.getKey() == null ? "" : e.getKey().toLowerCase(Locale.ROOT);
            if (!Ledger.CATEGORIES.contains(category)) {
                throw ApiException.invalidField("budgets", "Unknown category.");
            }
            BigDecimal amount = e.getValue();
            if (amount == null) {
                continue;
            }
            if (amount.signum() < 0 || amount.compareTo(BUDGET_MAX) > 0
                    || amount.stripTrailingZeros().scale() > 2) {
                throw ApiException.invalidField("budgets." + category,
                        "Budgets are ₹0 to ₹1,00,00,000 with at most 2 decimals.");
            }
            clean.put(category, amount.setScale(2, RoundingMode.UNNECESSARY));
        }
        users.lockById(userId).orElseThrow(AuthErrors::sessionExpired); // two saves at once: last one wins whole
        writeBudgets(userId, clean);
    }

    private void writeBudgets(String userId, Map<String, BigDecimal> budgets) {
        jdbc.sql("DELETE FROM budgets WHERE user_id = :userId").param("userId", userId).update();
        budgets.forEach((category, amount) -> jdbc.sql(
                "INSERT INTO budgets (user_id, category, amount) VALUES (:userId, :category, :amount)")
                .param("userId", userId)
                .param("category", category)
                .param("amount", amount)
                .update());
    }

    // ---------------------------------------------------------------- provisioning

    /**
     * A new customer's profile (registration or demo seeding). The customer id is new; the UPI
     * handle is {@code preferredUpi} if free, otherwise the same with digits added before "@".
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CustomerProfile create(String userId, LocalDate dob, String pan, String address, String city,
            String preferredUpi, String kycStatus, String tier, LocalDate memberSince) {
        String panEnc = null;
        if (pan != null) {
            String p = pan.strip().toUpperCase(Locale.ROOT);
            if (!PAN.matcher(p).matches()) {
                throw new IllegalArgumentException("Not a PAN");
            }
            panEnc = crypto.encrypt(p, CustomerProfile.panContext(userId));
        }
        CustomerProfile profile = new CustomerProfile(userId, newCustomerId(), dob, panEnc,
                Text.fit(address, ADDRESS_MAX), Text.fit(city, CITY_MAX), freeUpiHandle(preferredUpi), kycStatus,
                tier, memberSince, now());
        return profiles.save(profile);
    }

    /** Demo seeding: the dataset's budgets as they are. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void importBudgets(String userId, Map<String, BigDecimal> budgets) {
        Map<String, BigDecimal> clean = new LinkedHashMap<>();
        budgets.forEach((c, a) -> {
            if (!Ledger.CATEGORIES.contains(c) || a == null || a.signum() < 0) {
                throw new IllegalArgumentException("Bad demo budget " + c);
            }
            clean.put(c, a.setScale(2, RoundingMode.HALF_EVEN));
        });
        writeBudgets(userId, clean);
    }

    /** "NX" and 8 digits, as the app shows customer ids. */
    private String newCustomerId() {
        for (int i = 0; i < 8; i++) {
            String id = "NX" + Ids.digits(8);
            if (!profiles.existsByCustomerId(id)) {
                return id;
            }
        }
        throw new IllegalStateException("Could not find a free customer id");
    }

    private String freeUpiHandle(String preferred) {
        String handle = preferred == null ? "customer@nexa" : preferred.toLowerCase(Locale.ROOT);
        int at = handle.indexOf('@');
        String local = at > 0 ? handle.substring(0, at) : "customer";
        String psp = at > 0 ? handle.substring(at) : "@nexa";
        if (local.length() > 40) {
            local = local.substring(0, 40);
        }
        String candidate = local + psp;
        for (int i = 0; i < 10 && profiles.existsByUpiHandle(candidate); i++) {
            candidate = local + Ids.digits(i < 5 ? 3 : 6) + psp;
        }
        if (profiles.existsByUpiHandle(candidate)) {
            throw new IllegalStateException("Could not find a free UPI handle");
        }
        return candidate;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
