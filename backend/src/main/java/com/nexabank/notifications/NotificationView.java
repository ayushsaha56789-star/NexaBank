package com.nexabank.notifications;

import java.time.Instant;

/** A notification as the app's {@code AppNotification} model has it. A null link is left out. */
public record NotificationView(String id, String kind, String title, String body, Instant time, boolean read,
        String link) {

    public static NotificationView of(Notification n) {
        return new NotificationView(n.getId(), n.getKind(), n.getTitle(), n.getBody(), n.getCreatedAt(), n.isRead(),
                n.getLink());
    }
}
