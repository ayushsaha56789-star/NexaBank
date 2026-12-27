package com.nexabank.notifications;

import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads and writes a customer's notifications. Nothing here moves money. */
@Service
public class NotificationService {

    private final NotificationRepository notifications;
    private final Clock clock;

    public NotificationService(NotificationRepository notifications, Clock clock) {
        this.notifications = notifications;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<NotificationView> list(String userId) {
        return notifications.findNewest(userId, PageRequest.of(0, NotificationRules.LIST_SIZE)).stream()
                .map(NotificationView::of)
                .toList();
    }

    /** A notification the app posts itself: only the kinds in {@link NotificationRules#CLIENT_KINDS}. */
    @Transactional
    public NotificationView add(String userId, NewNotification req) {
        if (req == null) {
            throw ApiException.invalidField("kind", "Choose a notification kind.");
        }
        NotificationRules.clientKindProblem(req.kind()).ifPresent(m -> {
            throw ApiException.invalidField("kind", m);
        });
        if (req.title() == null || req.title().isBlank()) {
            throw ApiException.invalidField("title", "Enter a title.");
        }
        String link = req.link() == null || req.link().isBlank() ? null : req.link().strip();
        if (link != null && !NotificationRules.isValidLink(link)) {
            throw ApiException.invalidField("link", "Use an in-app link such as /app/bills.");
        }
        return NotificationView.of(insert(userId, req.kind(), req.title(), req.body(), link));
    }

    /**
     * Writes a server alert in the caller's transaction, so it is kept only if the action it
     * describes is. A link that is not an in-app route is dropped rather than failing the action.
     */
    @Transactional
    public void record(CustomerAlert alert) {
        if (!NotificationRules.KINDS.contains(alert.kind())) {
            throw new IllegalArgumentException("Unknown notification kind: " + alert.kind());
        }
        String link = NotificationRules.isValidLink(alert.link()) ? alert.link() : null;
        insert(alert.userId(), alert.kind(), alert.title(), alert.body(), link);
    }

    /** Marks the caller's notifications read. Unknown ids, and other customers' ids, are ignored. */
    @Transactional
    public void markRead(String userId, List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        if (ids.size() > NotificationRules.MAX_READ_IDS) {
            throw ApiException.invalidField("ids", "Mark at most " + NotificationRules.MAX_READ_IDS + " notifications at a time.");
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String id : ids) {
            if (id != null && !id.isBlank()) {
                unique.add(id);
            }
        }
        if (!unique.isEmpty()) {
            notifications.markRead(userId, unique);
        }
    }

    private Notification insert(String userId, String kind, String title, String body, String link) {
        Notification saved = notifications.save(new Notification(userId, kind,
                NotificationRules.fit(title, NotificationRules.MAX_TITLE),
                NotificationRules.fit(body, NotificationRules.MAX_BODY), link, clock.instant()));
        prune(userId);
        return saved;
    }

    /** Keeps the newest {@link NotificationRules#KEEP} so one customer's list cannot grow without end. */
    private void prune(String userId) {
        List<String> old = notifications.findIdsNewestFirst(userId,
                PageRequest.of(1, NotificationRules.KEEP));
        if (!old.isEmpty()) {
            notifications.deleteAllByIdInBatch(old);
        }
    }

    /** The body of {@code POST /notifications}. */
    public record NewNotification(String kind, String title, String body, String link) {
    }
}
