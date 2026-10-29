package com.ledgerflow.notification.web;

import com.ledgerflow.notification.application.NotificationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/notifications")
public class NotificationController {

    private final NotificationService notifications;

    public NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    @GetMapping
    public Map<String, Object> recent(@RequestParam(required = false) String customerId,
                                      @RequestParam(defaultValue = "50") int limit) {
        return Map.of("counts", notifications.countsByStatus(),
                "items", notifications.recent(customerId, Math.min(Math.max(limit, 1), 200)));
    }
}
