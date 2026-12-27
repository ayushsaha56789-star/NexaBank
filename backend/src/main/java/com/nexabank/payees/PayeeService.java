package com.nexabank.payees;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.nexabank.audit.AuditActions;
import com.nexabank.audit.AuditService;
import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.common.Ids;
import com.nexabank.common.PaymentIds;
import com.nexabank.common.Text;
import com.nexabank.config.NexaProperties;
import com.nexabank.ledger.LedgerService;

/**
 * Saved beneficiaries. A new payee raises a security alert (an attacker adding their own
 * account is the first step of most account-takeover fraud) and starts a cooling period in
 * which transfers to it are capped; see the transfer service.
 */
@Service
public class PayeeService {

    static final int MAX_PAYEES = 100;
    private static final int BANK_MAX = 60;
    private static final int NICKNAME_MAX = 40;

    private final PayeeRepository payees;
    private final PayeeAccounts accounts;
    private final LedgerService ledger;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final NexaProperties props;
    private final Clock clock;

    public PayeeService(PayeeRepository payees, PayeeAccounts accounts, LedgerService ledger, AuditService audit,
            ApplicationEventPublisher events, NexaProperties props, Clock clock) {
        this.payees = payees;
        this.accounts = accounts;
        this.ledger = ledger;
        this.audit = audit;
        this.events = events;
        this.props = props;
        this.clock = clock;
    }

    public record NewPayee(String name, String bank, String accountNumber, String ifsc, String upiId,
            String nickname, Boolean favourite) {
    }

    public record PayeeEdit(String nickname, Boolean favourite) {
    }

    @Transactional(readOnly = true)
    public List<PayeeView> list(String userId) {
        return payees.listFor(userId).stream().map(PayeeView::of).toList();
    }

    @Transactional
    public PayeeView add(String userId, NewPayee req) {
        String name = PaymentIds.beneficiaryName("name", req.name());
        String bank = Text.require("bank", req.bank(), BANK_MAX, "Bank");
        String number = PaymentIds.accountNumber("accountNumber", req.accountNumber());
        String ifsc = PaymentIds.ifsc("ifsc", req.ifsc());
        String upiId = PaymentIds.optionalUpiId("upiId", req.upiId());
        String nickname = Text.optional("nickname", req.nickname(), NICKNAME_MAX, "Nickname");

        ledger.lockCustomer(userId); // serializes the limit and duplicate checks for this customer
        if (payees.existsByUserIdAndAccountHashAndIfsc(userId, accounts.hash(userId, number), ifsc)) {
            throw ApiException.conflict("PAYEE_EXISTS", "This payee is already saved.");
        }
        if (payees.countByUserId(userId) >= MAX_PAYEES) {
            throw ApiException.rule("PAYEE_LIMIT", "You can save up to " + MAX_PAYEES + " payees.");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        NexaProperties.Limits limits = props.limits();
        if (payees.countByUserIdAndCreatedAtGreaterThanEqual(userId, now.minus(limits.newPayeeWindow()))
                >= limits.newPayeesPerWindow()) {
            throw ApiException.rule("PAYEE_LIMIT", "You can add up to " + limits.newPayeesPerWindow()
                    + " payees in " + limits.newPayeeWindow().toHours() + " hours. Try again later.");
        }
        String payeeId = Ids.newId(Ids.PAYEE);
        PayeeAccounts.Sealed account = accounts.seal(payeeId, userId, number);
        Payee payee = new Payee(payeeId, userId, name, nickname, bank, account, ifsc, upiId,
                Boolean.TRUE.equals(req.favourite()), null, now);
        try {
            payees.saveAndFlush(payee);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("PAYEE_EXISTS", "This payee is already saved.");
        }
        String last4 = number.substring(number.length() - 4);
        events.publishEvent(new CustomerAlert(userId, "security", "New payee added",
                name + " · " + bank + " ••••" + last4, "/app/transfers"));
        audit.record(AuditActions.PAYEE_ADD, AuditService.SUCCESS, userId,
                "payee=" + payee.getId() + " ifsc=" + ifsc + " account=" + account.masked());
        return PayeeView.of(payee);
    }

    /** Nickname and favourite only; the bank details of a saved payee never change. */
    @Transactional
    public PayeeView edit(String userId, String payeeId, PayeeEdit req) {
        String nickname = Text.optional("nickname", req.nickname(), NICKNAME_MAX, "Nickname");
        Payee payee = find(userId, payeeId);
        payee.edit(nickname, Boolean.TRUE.equals(req.favourite()), clock.instant().truncatedTo(ChronoUnit.MICROS));
        audit.record(AuditActions.PAYEE_UPDATE, AuditService.SUCCESS, userId, "payee=" + payee.getId());
        return PayeeView.of(payee);
    }

    /** One of the customer's payees, for a transfer (in the transfer's transaction). 404 if not theirs. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Payee forTransfer(String userId, String payeeId) {
        return find(userId, payeeId);
    }

    private Payee find(String userId, String payeeId) {
        if (!Ids.looksLike(payeeId, Ids.PAYEE)) {
            throw ApiException.notFound("Payee");
        }
        return payees.findByIdAndUserId(payeeId, userId).orElseThrow(() -> ApiException.notFound("Payee"));
    }
}
