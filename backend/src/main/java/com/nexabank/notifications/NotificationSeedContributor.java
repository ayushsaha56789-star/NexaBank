package com.nexabank.notifications;

import com.nexabank.seed.DemoSeedContributor;
import com.nexabank.seed.SeedContext;
import com.nexabank.seed.SeedNotification;
import org.springframework.stereotype.Component;

/** Writes the demo customer's notification history as the dataset has it, read ones included. */
@Component
public class NotificationSeedContributor implements DemoSeedContributor {

    private final NotificationRepository notifications;

    public NotificationSeedContributor(NotificationRepository notifications) {
        this.notifications = notifications;
    }

    @Override
    public int order() {
        return 900;
    }

    @Override
    public void seed(SeedContext ctx) {
        for (SeedNotification s : ctx.dataset().notifications()) {
            Notification n = new Notification(ctx.userId(), s.kind(),
                    NotificationRules.fit(s.title(), NotificationRules.MAX_TITLE),
                    NotificationRules.fit(s.body(), NotificationRules.MAX_BODY),
                    NotificationRules.isValidLink(s.link()) ? s.link() : null, s.time());
            if (s.read()) {
                n.markRead();
            }
            notifications.save(n);
        }
    }
}
