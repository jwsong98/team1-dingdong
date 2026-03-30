package com.ddbb.dingdong.infrastructure.notification;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@ConditionalOnProperty(name = "fcm.enabled", havingValue = "false")
public class NoopNotificationSender implements NotificationSender {
    @Override
    public void send(String title, String content, List<Long> userIds) {
        log.debug("Skipping push notification in stress mode: title={}, userIds={}", title, userIds);
    }
}
