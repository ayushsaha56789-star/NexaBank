package com.nexabank.notifications;

import com.nexabank.common.CustomerAlert;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Turns {@link CustomerAlert} events into notifications. Synchronous on purpose: the row is
 * written in the publisher's transaction and rolls back with it.
 */
@Component
public class NotificationAlertListener {

    private final NotificationService service;

    public NotificationAlertListener(NotificationService service) {
        this.service = service;
    }

    @EventListener
    public void on(CustomerAlert alert) {
        service.record(alert);
    }
}
