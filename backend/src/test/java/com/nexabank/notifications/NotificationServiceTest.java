package com.nexabank.notifications;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nexabank.common.ApiException;
import com.nexabank.common.CustomerAlert;
import com.nexabank.notifications.NotificationService.NewNotification;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;

class NotificationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-27T06:30:00Z");
    private static final String USER = "usr_aaaaaaaaaaaaaaaaaaaa";

    private NotificationRepository repo;
    private NotificationService service;

    @BeforeEach
    void setUp() {
        repo = mock(NotificationRepository.class);
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(repo.findIdsNewestFirst(anyString(), any())).thenReturn(List.of());
        service = new NotificationService(repo, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void theAppPostsAReminder() {
        NotificationView v = service.add(USER, new NewNotification("reminder", " BESCOM biller added ",
                "₹2,340 due on 6 Jan.", "/app/bills"));
        assertEquals("reminder", v.kind());
        assertEquals("BESCOM biller added", v.title());
        assertEquals(NOW, v.time());
        assertEquals(false, v.read());
        assertEquals("/app/bills", v.link());
        ArgumentCaptor<Notification> saved = ArgumentCaptor.forClass(Notification.class);
        verify(repo).save(saved.capture());
        assertEquals(USER, saved.getValue().getUserId());
    }

    @Test
    void theAppCannotPostMoneyOrSecurityAlerts() {
        for (String kind : List.of("credit", "debit", "security", "nope")) {
            ApiException e = assertThrows(ApiException.class,
                    () -> service.add(USER, new NewNotification(kind, "₹50,000 credited", "", null)));
            assertEquals(400, e.status().value(), kind);
        }
        verify(repo, never()).save(any());
    }

    @Test
    void aPostNeedsATitleAndAnInAppLink() {
        assertThrows(ApiException.class, () -> service.add(USER, new NewNotification("info", "  ", "body", null)));
        assertThrows(ApiException.class,
                () -> service.add(USER, new NewNotification("info", "Hi", "body", "https://example.com")));
        assertThrows(ApiException.class, () -> service.add(USER, null));
        NotificationView blankLink = service.add(USER, new NewNotification("info", "Hi", null, "  "));
        assertNull(blankLink.link());
        assertEquals("", blankLink.body());
    }

    @Test
    void longTextIsShortened() {
        NotificationView v = service.add(USER, new NewNotification("info", "t".repeat(150), "b".repeat(400), null));
        assertEquals(100, v.title().length());
        assertEquals(300, v.body().length());
    }

    @Test
    void aServerAlertIsWrittenAndABadLinkIsDropped() {
        service.record(new CustomerAlert(USER, "security", "New sign-in", "Chrome on Windows", "https://example.com"));
        ArgumentCaptor<Notification> saved = ArgumentCaptor.forClass(Notification.class);
        verify(repo).save(saved.capture());
        assertEquals("security", saved.getValue().getKind());
        assertNull(saved.getValue().getLink());
        assertThrows(IllegalArgumentException.class,
                () -> service.record(new CustomerAlert(USER, "alert", "x", "y", null)));
    }

    @Test
    void oldNotificationsArePrunedPastTheNewestTwoHundred() {
        when(repo.findIdsNewestFirst(eq(USER), any())).thenReturn(List.of("ntf_old1", "ntf_old2"));
        service.add(USER, new NewNotification("info", "Hi", "", null));
        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(repo).findIdsNewestFirst(eq(USER), page.capture());
        assertEquals(200, page.getValue().getOffset());
        verify(repo).deleteAllByIdInBatch(List.of("ntf_old1", "ntf_old2"));
    }

    @Test
    void markingReadIsScopedToTheCallerAndBounded() {
        service.markRead(USER, null);
        service.markRead(USER, List.of());
        verify(repo, never()).markRead(anyString(), anyCollection());

        List<String> ids = new ArrayList<>(List.of("ntf_a", "ntf_b", "ntf_a", " "));
        ids.add(null);
        service.markRead(USER, ids);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<String>> marked = ArgumentCaptor.forClass(Collection.class);
        verify(repo).markRead(eq(USER), marked.capture());
        assertEquals(Set.of("ntf_a", "ntf_b"), Set.copyOf(marked.getValue()));

        List<String> tooMany = java.util.stream.IntStream.range(0, 201).mapToObj(i -> "ntf_" + i).toList();
        assertThrows(ApiException.class, () -> service.markRead(USER, tooMany));
    }
}
