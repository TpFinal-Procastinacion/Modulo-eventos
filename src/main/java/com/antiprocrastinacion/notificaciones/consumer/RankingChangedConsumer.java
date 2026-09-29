package com.antiprocrastinacion.notificaciones.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.antiprocrastinacion.notificaciones.event.model.RankEntry;
import com.antiprocrastinacion.notificaciones.event.model.RankingChangedEvent;
import com.antiprocrastinacion.notificaciones.repository.FirestoreReadRepository;
import com.antiprocrastinacion.notificaciones.service.FcmNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@Slf4j
public class RankingChangedConsumer {

    private final FirestoreReadRepository repository;
    private final FcmNotificationService fcmService;
    private final ObjectMapper objectMapper;

    private static final String EVENT = "ranking_changed";
    private static final String TITLE = "Ranking del grupo";
    private static final String BODY  = "Te pasaron en el ranking 📉";

    @RabbitListener(queues = "ranking_changed")
    public void handle(String payload,
                       Channel channel,
                       @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {

        RankingChangedEvent event;
        try {
            event = objectMapper.readValue(payload, RankingChangedEvent.class);
        } catch (Exception e) {
            log.error("{} payload malformed error={}", EVENT, e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (event.getGroupId() == null || event.getPreviousRanking() == null
                || event.getNewRanking() == null) {
            log.error("{} groupId={} missing required field error=null field after deserialization",
                    EVENT, event.getGroupId());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (event.getPreviousRanking().isEmpty()) {
            log.warn("{} groupId={} previousRanking empty, no recipients", EVENT, event.getGroupId());
            channel.basicAck(deliveryTag, false);
            return;
        }

        Map<String, Integer> previousRankMap = event.getPreviousRanking().stream()
                .collect(Collectors.toMap(RankEntry::getUserId, RankEntry::getRank));

        List<String> recipients = event.getNewRanking().stream()
                .filter(e -> {
                    Integer prev = previousRankMap.get(e.getUserId());
                    return prev != null && e.getRank() > prev;
                })
                .map(RankEntry::getUserId)
                .collect(Collectors.toList());

        for (String userId : recipients) {
            Optional<String> tokenOpt;
            try {
                tokenOpt = repository.getFcmToken(userId);
            } catch (RuntimeException e) {
                log.error("{} groupId={} Firestore failed error={}",
                        EVENT, event.getGroupId(), e.getMessage());
                channel.basicNack(deliveryTag, false, false);
                return;
            }

            if (tokenOpt.isEmpty()) {
                log.warn("FCM userId={} groupId={} event={} result=SKIPPED_NO_TOKEN",
                        userId, event.getGroupId(), EVENT);
                continue;
            }

            boolean sent = fcmService.send(tokenOpt.get(), TITLE, BODY);
            if (sent) {
                log.info("FCM userId={} groupId={} event={} result=SENT",
                        userId, event.getGroupId(), EVENT);
            } else {
                log.warn("FCM userId={} groupId={} event={} result=SKIPPED_INVALID_TOKEN",
                        userId, event.getGroupId(), EVENT);
            }
        }

        channel.basicAck(deliveryTag, false);
    }
}
