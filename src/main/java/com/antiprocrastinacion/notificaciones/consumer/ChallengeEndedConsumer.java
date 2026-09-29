package com.antiprocrastinacion.notificaciones.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.antiprocrastinacion.notificaciones.event.model.ChallengeEndedEvent;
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
public class ChallengeEndedConsumer {

    private final FirestoreReadRepository repository;
    private final FcmNotificationService fcmService;
    private final ObjectMapper objectMapper;

    private static final String EVENT = "challenge_ended";
    private static final String TITLE = "¡Desafío finalizado!";
    private static final String BODY  = "¡Ganaste el desafío! 🏆";

    @RabbitListener(queues = "challenge_ended")
    public void handle(String payload,
                       Channel channel,
                       @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {

        ChallengeEndedEvent event;
        try {
            event = objectMapper.readValue(payload, ChallengeEndedEvent.class);
        } catch (Exception e) {
            log.error("{} payload malformed error={}", EVENT, e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (!StringUtils.hasText(event.getGroupId()) || !StringUtils.hasText(event.getChallengeId())) {
            log.error("{} groupId={} missing required field error=null or blank field",
                    EVENT, event.getGroupId());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        Optional<String> winnerOpt;
        try {
            winnerOpt = repository.getChallengeWinner(event.getGroupId(), event.getChallengeId());
        } catch (RuntimeException e) {
            log.error("{} groupId={} challengeId={} Firestore failed error={}",
                    EVENT, event.getGroupId(), event.getChallengeId(), e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (winnerOpt.isEmpty()) {
            log.warn("{} groupId={} challengeId={} winner not found",
                    EVENT, event.getGroupId(), event.getChallengeId());
            channel.basicAck(deliveryTag, false);
            return;
        }

        String winnerId = winnerOpt.get();

        Optional<String> tokenOpt;
        try {
            tokenOpt = repository.getFcmToken(winnerId);
        } catch (RuntimeException e) {
            log.error("{} groupId={} challengeId={} Firestore failed error={}",
                    EVENT, event.getGroupId(), event.getChallengeId(), e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (tokenOpt.isEmpty()) {
            log.warn("FCM userId={} groupId={} event={} result=SKIPPED_NO_TOKEN",
                    winnerId, event.getGroupId(), EVENT);
            channel.basicAck(deliveryTag, false);
            return;
        }

        boolean sent = fcmService.send(tokenOpt.get(), TITLE, BODY);
        if (sent) {
            log.info("FCM userId={} groupId={} event={} result=SENT",
                    winnerId, event.getGroupId(), EVENT);
        } else {
            log.warn("FCM userId={} groupId={} event={} result=SKIPPED_INVALID_TOKEN",
                    winnerId, event.getGroupId(), EVENT);
        }

        channel.basicAck(deliveryTag, false);
    }
}
