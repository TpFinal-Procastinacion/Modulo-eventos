package com.mtn.eventos.publisher;

import com.mtn.eventos.config.RabbitMqConfig;
import com.mtn.eventos.event.ChallengeEndedEvent;
import com.mtn.eventos.event.ChallengeStartedEvent;
import com.mtn.eventos.event.MemberJoinedEvent;
import com.mtn.eventos.event.RankingChangedEvent;
import com.mtn.eventos.event.StreakAtRiskEvent;
import com.mtn.eventos.event.StreakBrokenEvent;
import com.mtn.eventos.event.StreakMilestoneEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;

@Slf4j
@Service
@RequiredArgsConstructor
public class EventPublisher {

    private static final int MAX_ATTEMPTS = 3;
    private static final long INITIAL_BACKOFF_MS = 500L;

    private final RabbitTemplate rabbitTemplate;

    public void publishRankingChanged(RankingChangedEvent event) {
        publish(RabbitMqConfig.RANKING_CHANGED_QUEUE, event, "groupId=" + event.getGroupId());
    }

    public void publishChallengeEnded(ChallengeEndedEvent event) {
        publish(RabbitMqConfig.CHALLENGE_ENDED_QUEUE, event,
                "groupId=" + event.getGroupId() + ", challengeId=" + event.getChallengeId());
    }

    public void publishStreakBroken(StreakBrokenEvent event) {
        publish(RabbitMqConfig.STREAK_BROKEN_QUEUE, event,
                "userId=" + event.getUserId() + ", groupId=" + event.getGroupId());
    }

    public void publishChallengeStarted(ChallengeStartedEvent event) {
        publish(RabbitMqConfig.CHALLENGE_STARTED_QUEUE, event,
                "groupId=" + event.getGroupId() + ", challengeId=" + event.getChallengeId());
    }

    public void publishMemberJoined(MemberJoinedEvent event) {
        publish(RabbitMqConfig.MEMBER_JOINED_QUEUE, event,
                "userId=" + event.getUserId() + ", groupId=" + event.getGroupId());
    }

    public void publishStreakMilestone(StreakMilestoneEvent event) {
        publish(RabbitMqConfig.STREAK_MILESTONE_QUEUE, event,
                "userId=" + event.getUserId() + ", streakDays=" + event.getStreakDays());
    }

    public void publishStreakAtRisk(StreakAtRiskEvent event) {
        publish(RabbitMqConfig.STREAK_AT_RISK_QUEUE, event,
                "userId=" + event.getUserId() + ", streakDays=" + event.getStreakDays());
    }

    private void publish(String queue, Object event, String contextFields) {
        long backoffMs = INITIAL_BACKOFF_MS;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                rabbitTemplate.convertAndSend(RabbitMqConfig.EVENTS_EXCHANGE, queue, event);
                log.info("Evento publicado en RabbitMQ: eventType={}, exchange={}, {}, attempts={}",
                        queue, RabbitMqConfig.EVENTS_EXCHANGE, contextFields, attempt);
                return;
            } catch (RuntimeException ex) {
                if (attempt == MAX_ATTEMPTS) {
                    logExhausted(queue, event, contextFields, attempt, ex);
                    return;
                }
                if (!sleepBackoff(backoffMs)) {
                    logExhausted(queue, event, contextFields, attempt, ex);
                    return;
                }
                backoffMs *= 2;
            }
        }
    }

    private boolean sleepBackoff(long backoffMs) {
        try {
            Thread.sleep(backoffMs);
            return true;
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void logExhausted(String queue, Object event, String contextFields, int attempts, RuntimeException ex) {
        log.error("Fallo al publicar evento en RabbitMQ tras agotar reintentos: "
                        + "eventType={}, queue={}, {}, attempts={}, exceptionType={}, exceptionMessage={}, payload={}",
                queue, queue, contextFields, attempts,
                ex.getClass().getSimpleName(), ex.getMessage(), serialize(event));
    }

    private String serialize(Object event) {
        try {
            Message message = rabbitTemplate.getMessageConverter().toMessage(event, new MessageProperties());
            return new String(message.getBody(), StandardCharsets.UTF_8);
        } catch (RuntimeException ex) {
            return "<no se pudo serializar: " + ex.getClass().getSimpleName() + ": " + ex.getMessage() + ">";
        }
    }
}
