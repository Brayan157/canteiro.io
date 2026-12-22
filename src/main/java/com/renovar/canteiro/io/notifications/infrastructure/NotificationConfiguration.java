package com.renovar.canteiro.io.notifications.infrastructure;

import com.renovar.canteiro.io.notifications.application.NotificationDeliveryProperties;
import com.renovar.canteiro.io.notifications.application.UserNoticeProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({NotificationEmailProperties.class, NotificationDeliveryProperties.class,
        UserNoticeProperties.class})
public class NotificationConfiguration {
}
