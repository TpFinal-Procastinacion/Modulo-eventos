package com.antiprocrastinacion.notificaciones.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.antiprocrastinacion.notificaciones.event.model.StreakBrokenEvent;
import com.antiprocrastinacion.notificaciones.repository.FirestoreReadRepository;
import com.antiprocrastinacion.notificaciones.service.FcmNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.util.Optional;

@Component
@RequiredArgsConstructor
@Slf4j
public class StreakBrokenConsumer {

    private final FirestoreReadRepository repository;
    private final FcmNotificationService fcmService;
    private final ObjectMapper objectMapper;

    private static final String EVENT = "streak_broken";
    private static final String TITLE = "¡Tu racha se interrumpió!";
    private static final String BODY  = "Perdiste tu racha 😔";

    @RabbitListener(queues = "streak_broken")
    public void handle(String payload,
                       Channel channel,
                       @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {

        StreakBrokenEvent event;
        try {
            event = objectMapper.readValue(payload, StreakBrokenEvent.class);
        } catch (Exception e) {
            log.error("{} payload malformed error={}", EVENT, e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (!StringUtils.hasText(event.getUserId()) || !StringUtils.hasText(event.getGroupId())) {
            log.error("{} missing required field error=null or blank field", EVENT);
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        Optional<String> tokenOpt;
        try {
            tokenOpt = repository.getFcmToken(event.getUserId());
        } catch (RuntimeException e) {
            log.error("{} userId={} groupId={} Firestore failed error={}",
                    EVENT, event.getUserId(), event.getGroupId(), e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (tokenOpt.isEmpty()) {
            log.warn("FCM userId={} groupId={} event={} result=SKIPPED_NO_TOKEN",
                    event.getUserId(), event.getGroupId(), EVENT);
            channel.basicAck(deliveryTag, false);
            return;
        }

        boolean sent = fcmService.send(tokenOpt.get(), TITLE, BODY);
        if (sent) {
            log.info("FCM userId={} groupId={} event={} result=SENT",
                    event.getUserId(), event.getGroupId(), EVENT);
        } else {
            log.warn("FCM userId={} groupId={} event={} result=SKIPPED_INVALID_TOKEN",
                    event.getUserId(), event.getGroupId(), EVENT);
        }

        channel.basicAck(deliveryTag, false);
    }
}
