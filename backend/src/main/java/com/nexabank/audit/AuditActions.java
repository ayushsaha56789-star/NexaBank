package com.nexabank.audit;

/** Audit action names. Stable: dashboards and alerts key on them. */
public final class AuditActions {

    public static final String LOGIN_PASSWORD = "AUTH_LOGIN_PASSWORD";
    public static final String LOGIN_OTP = "AUTH_LOGIN_OTP";
    public static final String LOGIN_LOCKED = "AUTH_LOGIN_LOCKED";
    public static final String OTP_RESEND = "AUTH_OTP_RESEND";
    public static final String REGISTER_OTP = "AUTH_REGISTER_OTP";
    public static final String REGISTER_VERIFY = "AUTH_REGISTER_VERIFY";
    public static final String REGISTER = "AUTH_REGISTER";
    public static final String REFRESH_REUSE = "AUTH_REFRESH_REUSE";
    public static final String LOGOUT = "AUTH_LOGOUT";
    public static final String SESSION_REVOKE = "AUTH_SESSION_REVOKE";
    public static final String SESSIONS_REVOKE_OTHERS = "AUTH_SESSIONS_REVOKE_OTHERS";
    public static final String PASSWORD_CHANGE = "AUTH_PASSWORD_CHANGE";
    public static final String MPIN_VERIFY = "AUTH_MPIN_VERIFY";
    public static final String MPIN_LOCKED = "AUTH_MPIN_LOCKED";
    public static final String MPIN_CHANGE = "AUTH_MPIN_CHANGE";
    public static final String MPIN_SET = "AUTH_MPIN_SET";
    public static final String STEP_UP_REFUSED = "AUTH_STEP_UP_REFUSED";

    public static final String TRANSFER = "MONEY_TRANSFER";
    public static final String ADD_MONEY = "MONEY_ADD";
    public static final String PAYEE_ADD = "PAYEE_ADD";
    public static final String PAYEE_UPDATE = "PAYEE_UPDATE";
    public static final String PROFILE_UPDATE = "PROFILE_UPDATE";

    public static final String ADMIN_USER_VIEW = "ADMIN_USER_VIEW";
    public static final String ADMIN_USER_LOCK = "ADMIN_USER_LOCK";
    public static final String ADMIN_USER_UNLOCK = "ADMIN_USER_UNLOCK";
    public static final String ADMIN_SESSIONS_REVOKE = "ADMIN_SESSIONS_REVOKE";
    public static final String ADMIN_AUDIT_READ = "ADMIN_AUDIT_READ";
    public static final String ADMIN_BOOTSTRAP = "ADMIN_BOOTSTRAP";
    public static final String DEMO_CUSTOMER_CREATED = "DEMO_CUSTOMER_CREATED";

    // bills, cards, goals, deposits
    public static final String CARD_UPDATE = "CARD_UPDATE";
    public static final String CARD_REVEAL = "CARD_REVEAL";
    public static final String CARD_BLOCK = "CARD_BLOCK";
    public static final String CARD_REPLACE = "CARD_REPLACE";
    public static final String CARD_PAYMENT = "MONEY_CARD_PAYMENT";
    public static final String CARD_REDEEM = "CARD_REDEEM";
    public static final String BILLER_ADD = "BILLER_ADD";
    public static final String BILLER_UPDATE = "BILLER_UPDATE";
    public static final String BILL_PAYMENT = "MONEY_BILL_PAYMENT";
    public static final String GOAL_ADD = "GOAL_ADD";
    public static final String GOAL_UPDATE = "GOAL_UPDATE";
    public static final String GOAL_FUNDING = "MONEY_GOAL_FUNDING";
    public static final String GOAL_DELETE = "GOAL_DELETE";
    public static final String DEPOSIT_OPEN = "MONEY_DEPOSIT_OPEN";

    private AuditActions() {
    }
}
