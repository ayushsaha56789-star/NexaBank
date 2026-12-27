package com.nexabank.notifications;

import com.nexabank.notifications.NotificationService.NewNotification;
import com.nexabank.security.CurrentUser;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The customer's notifications: the bell menu and the notifications page. */
@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {

    private final NotificationService service;

    public NotificationController(NotificationService service) {
        this.service = service;
    }

    @GetMapping
    public List<NotificationView> list(@AuthenticationPrincipal CurrentUser me) {
        return service.list(me.userId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public NotificationView add(@AuthenticationPrincipal CurrentUser me, @RequestBody NewNotification body) {
        return service.add(me.userId(), body);
    }

    @PatchMapping("/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markRead(@AuthenticationPrincipal CurrentUser me, @RequestBody MarkRead body) {
        service.markRead(me.userId(), body == null ? null : body.ids());
    }

    /** The body of {@code PATCH /notifications/read}. */
    public record MarkRead(List<String> ids) {
    }
}
