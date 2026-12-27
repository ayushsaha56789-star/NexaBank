package com.nexabank.notifications;

import com.nexabank.common.AssignedIdEntity;
import com.nexabank.common.Ids;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;

/** An in-app notification. Kind holds the app's value ("credit", "security", ...). */
@Entity
@Table(name = "notifications")
public class Notification extends AssignedIdEntity {

    @Id
    @Column(name = "id")
    private String id;

    @Column(name = "user_id")
    private String userId;

    @Column(name = "kind")
    private String kind;

    @Column(name = "title")
    private String title;

    @Column(name = "body")
    private String body;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "is_read")
    private boolean read;

    @Column(name = "link")
    private String link;

    protected Notification() {
    }

    /** An unread notification. Text must already fit its columns: see {@link NotificationRules}. */
    public Notification(String userId, String kind, String title, String body, String link, Instant createdAt) {
        this.id = Ids.newId(Ids.NOTIFICATION);
        this.userId = Objects.requireNonNull(userId, "userId");
        this.kind = Objects.requireNonNull(kind, "kind");
        this.title = Objects.requireNonNull(title, "title");
        this.body = Objects.requireNonNull(body, "body");
        this.link = link;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public void markRead() {
        this.read = true;
    }

    @Override
    public String getId() {
        return id;
    }

    public String getUserId() {
        return userId;
    }

    public String getKind() {
        return kind;
    }

    public String getTitle() {
        return title;
    }

    public String getBody() {
        return body;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public boolean isRead() {
        return read;
    }

    public String getLink() {
        return link;
    }
}
