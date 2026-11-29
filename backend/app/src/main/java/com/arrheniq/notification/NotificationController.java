package com.arrheniq.notification;

import com.arrheniq.kernel.security.AuthenticatedOnly;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** The bell: the signed-in user's notifications. */
@RestController
public class NotificationController {

    private final NotificationService notifications;

    NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    @AuthenticatedOnly
    @GetMapping("/api/v1/notifications")
    public NotificationService.Inbox mine() {
        return notifications.mine();
    }

    @AuthenticatedOnly
    @PostMapping("/api/v1/notifications/{id}/read")
    public NotificationService.Inbox read(@PathVariable("id") UUID id) {
        return notifications.markRead(id);
    }

    @AuthenticatedOnly
    @PostMapping("/api/v1/notifications/read-all")
    public NotificationService.Inbox readAll() {
        return notifications.markAllRead();
    }
}
