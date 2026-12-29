package com.ute.utecommerce.service;

import com.ute.utecommerce.entity.Notification;
import com.ute.utecommerce.repository.NotificationRepository;
import com.ute.utecommerce.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class Notifier {
    /** Delivered to open sockets only after the surrounding transaction commits. */
    public record Push(Long userId, String type, Object data) {}

    private final NotificationRepository notifications;
    private final UserRepository users;
    private final ApplicationEventPublisher events;

    @Transactional(propagation = Propagation.MANDATORY)
    public void notify(Long userId, String type, String title, String content, String targetUrl) {
        Notification row = new Notification();
        row.setUser(users.getReferenceById(userId));
        row.setType(type);
        row.setTitle(title);
        row.setContent(content);
        row.setTargetUrl(targetUrl);
        notifications.save(row);
        events.publishEvent(new Push(userId, "notification",
                java.util.Map.of("title", title, "content", content, "targetUrl", targetUrl)));
    }

    public void push(Long userId, String type, Object data) {
        events.publishEvent(new Push(userId, type, data));
    }
}
