package com.adcausalrisk.backend.notification;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Current user's in-app notifications. */
@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    private final NotificationService service;

    public NotificationController(NotificationService service) {
        this.service = service;
    }

    @GetMapping
    public Envelope<NotificationService.NotificationPage> list(
            @RequestParam(defaultValue = "20") int limit, Authentication authentication) {
        return Envelope.success(service.list(principal(authentication), limit));
    }

    @GetMapping("/unread-count")
    public Envelope<Map<String, Long>> unread(Authentication authentication) {
        return Envelope.success(Map.of("count", service.unreadCount(principal(authentication))));
    }

    @PostMapping("/{id}/read")
    public Envelope<Void> markRead(@PathVariable long id, Authentication authentication) {
        service.markRead(principal(authentication), id);
        return Envelope.success(null);
    }

    @PostMapping("/read-all")
    public Envelope<Map<String, Integer>> markAllRead(Authentication authentication) {
        return Envelope.success(Map.of("updated", service.markAllRead(principal(authentication))));
    }

    private static AppUserPrincipal principal(Authentication authentication) {
        return (AppUserPrincipal) authentication.getPrincipal();
    }
}
