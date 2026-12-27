package com.nexabank.auth;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import com.nexabank.common.CustomerAlert;

/**
 * In-app "security" notifications for credential and device events. Customers only: staff
 * accounts have no notification inbox. Publish inside the transaction that made the change.
 */
@Component
public class SecurityAlerts {

    static final String LINK = "/app/settings?section=security";

    private final ApplicationEventPublisher events;

    public SecurityAlerts(ApplicationEventPublisher events) {
        this.events = events;
    }

    public void send(User user, String title, String body) {
        if (user.hasRole(Role.CUSTOMER)) {
            events.publishEvent(new CustomerAlert(user.getId(), "security", title, body, LINK));
        }
    }

    /** For callers that know the user is a customer but don't hold the entity. */
    public void sendToCustomer(String userId, String title, String body) {
        events.publishEvent(new CustomerAlert(userId, "security", title, body, LINK));
    }
}
