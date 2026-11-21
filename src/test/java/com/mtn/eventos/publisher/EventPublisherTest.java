package com.mtn.eventos.publisher;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mtn.eventos.config.RabbitMqConfig;
import com.mtn.eventos.event.ChallengeEndedEvent;
import com.mtn.eventos.event.RankingChangedEvent;
import com.mtn.eventos.event.StreakBrokenEvent;
import com.mtn.eventos.event.ChallengeStartedEvent;
import com.mtn.eventos.event.MemberJoinedEvent;
import com.mtn.eventos.event.StreakAtRiskEvent;
import com.mtn.eventos.event.StreakMilestoneEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EventPublisherTest {

    private RabbitTemplate rabbitTemplate;
    private EventPublisher publisher;
    private Logger eventPublisherLogger;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void setUp() {
        rabbitTemplate = mock(RabbitTemplate.class);
        when(rabbitTemplate.getMessageConverter()).thenReturn(new Jackson2JsonMessageConverter());
        publisher = new EventPublisher(rabbitTemplate);

        eventPublisherLogger = (Logger) LoggerFactory.getLogger(EventPublisher.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        eventPublisherLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        eventPublisherLogger.detachAppender(logAppender);
    }

    // ---- publishRankingChanged / publishChallengeEnded / publishStreakBroken ----

    @Test
    void publishRankingChanged_routesThroughSharedExchangeWithSameReferenceAndLogsGroupId() {
        RankingChangedEvent event = ranking("g1");

        publisher.publishRankingChanged(event);

        verify(rabbitTemplate, times(1))
                .convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.RANKING_CHANGED_QUEUE), same(event));

        ILoggingEvent logEvent = onlyLogEvent();
        assertThat(logEvent.getLevel()).isEqualTo(Level.INFO);
        assertThat(logEvent.getFormattedMessage()).contains("groupId=g1");
    }

    @Test
    void publishChallengeEnded_routesThroughSharedExchangeWithSameReferenceAndLogsGroupIdAndChallengeId() {
        ChallengeEndedEvent event = challenge("g1", "c1");

        publisher.publishChallengeEnded(event);

        verify(rabbitTemplate, times(1))
                .convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.CHALLENGE_ENDED_QUEUE), same(event));

        ILoggingEvent logEvent = onlyLogEvent();
        assertThat(logEvent.getLevel()).isEqualTo(Level.INFO);
        assertThat(logEvent.getFormattedMessage()).contains("groupId=g1").contains("challengeId=c1");
    }

    @Test
    void publishStreakBroken_routesThroughSharedExchangeWithSameReferenceAndLogsUserIdAndGroupId() {
        StreakBrokenEvent event = streak("u1", "g1");

        publisher.publishStreakBroken(event);

        verify(rabbitTemplate, times(1))
                .convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.STREAK_BROKEN_QUEUE), same(event));

        ILoggingEvent logEvent = onlyLogEvent();
        assertThat(logEvent.getLevel()).isEqualTo(Level.INFO);
        assertThat(logEvent.getFormattedMessage()).contains("userId=u1").contains("groupId=g1");
    }

    @Test
    void publishChallengeStarted_routesThroughSharedExchange() {
        ChallengeStartedEvent event = new ChallengeStartedEvent("g1", "c1", "2026-01-01T00:00:00Z");

        publisher.publishChallengeStarted(event);

        verify(rabbitTemplate, times(1))
                .convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.CHALLENGE_STARTED_QUEUE), same(event));
        assertThat(onlyLogEvent().getFormattedMessage()).contains("groupId=g1").contains("challengeId=c1");
    }

    @Test
    void publishMemberJoined_routesThroughSharedExchange() {
        MemberJoinedEvent event = new MemberJoinedEvent("g1", "u1", "2026-01-01T00:00:00Z");

        publisher.publishMemberJoined(event);

        verify(rabbitTemplate, times(1))
                .convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.MEMBER_JOINED_QUEUE), same(event));
        assertThat(onlyLogEvent().getFormattedMessage()).contains("userId=u1").contains("groupId=g1");
    }

    @Test
    void publishStreakMilestone_routesThroughSharedExchange() {
        StreakMilestoneEvent event = new StreakMilestoneEvent("u1", 7, "2026-01-01T00:00:00Z");

        publisher.publishStreakMilestone(event);

        verify(rabbitTemplate, times(1))
                .convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.STREAK_MILESTONE_QUEUE), same(event));
        assertThat(onlyLogEvent().getFormattedMessage()).contains("userId=u1").contains("streakDays=7");
    }

    @Test
    void publishStreakAtRisk_routesThroughSharedExchange() {
        StreakAtRiskEvent event = new StreakAtRiskEvent("u1", 5, "2026-01-01T00:00:00Z");

        publisher.publishStreakAtRisk(event);

        verify(rabbitTemplate, times(1))
                .convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.STREAK_AT_RISK_QUEUE), same(event));
        assertThat(onlyLogEvent().getFormattedMessage()).contains("userId=u1").contains("streakDays=5");
    }

    // ---- mecanismo comun de reintento ----

    @Test
    void succeedsAfterOneRetry_resultsInExactlyTwoInvocations() {
        RankingChangedEvent event = ranking("g1");
        doThrow(new AmqpException("caida transitoria"))
                .doNothing()
                .when(rabbitTemplate).convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.RANKING_CHANGED_QUEUE), same(event));

        publisher.publishRankingChanged(event);

        verify(rabbitTemplate, times(2))
                .convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.RANKING_CHANGED_QUEUE), same(event));
    }

    @Test
    void persistentFailure_resultsInExactlyThreeInvocationsAndDoesNotPropagate() {
        RankingChangedEvent event = ranking("g1");
        doThrow(new AmqpException("rabbitmq caido"))
                .when(rabbitTemplate).convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.RANKING_CHANGED_QUEUE), same(event));

        assertDoesNotThrow(() -> publisher.publishRankingChanged(event));

        verify(rabbitTemplate, times(3))
                .convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.RANKING_CHANGED_QUEUE), same(event));
    }

    @Test
    void persistentFailure_backoffTakesAtLeast1500Milliseconds() {
        RankingChangedEvent event = ranking("g1");
        doThrow(new AmqpException("rabbitmq caido"))
                .when(rabbitTemplate).convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.RANKING_CHANGED_QUEUE), same(event));

        long start = System.nanoTime();
        publisher.publishRankingChanged(event);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMs).isGreaterThanOrEqualTo(1500L);
    }

    @Test
    void interruptedDuringBackoff_stopsRetryingWithoutPropagatingAndRestoresInterruptFlag() {
        RankingChangedEvent event = ranking("g1");
        doThrow(new AmqpException("rabbitmq caido"))
                .when(rabbitTemplate).convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.RANKING_CHANGED_QUEUE), same(event));

        Thread.currentThread().interrupt();
        try {
            assertDoesNotThrow(() -> publisher.publishRankingChanged(event));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }

        verify(rabbitTemplate, times(1))
                .convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.RANKING_CHANGED_QUEUE), same(event));
    }

    // ---- log de agotamiento sin stack trace ----

    @Test
    void exhaustedRetries_logsErrorWithSimpleExceptionNameMessageAndPayloadButNeverAThrowable() {
        RankingChangedEvent event = ranking("g1");
        doThrow(new AmqpException("rabbitmq caido"))
                .when(rabbitTemplate).convertAndSend(eq(RabbitMqConfig.EVENTS_EXCHANGE), eq(RabbitMqConfig.RANKING_CHANGED_QUEUE), same(event));

        publisher.publishRankingChanged(event);

        ILoggingEvent logEvent = onlyLogEvent();
        assertThat(logEvent.getLevel()).isEqualTo(Level.ERROR);
        assertThat(logEvent.getThrowableProxy()).isNull();

        String message = logEvent.getFormattedMessage();
        assertThat(message).doesNotContain("\tat ");
        assertThat(message).contains("AmqpException");
        assertThat(message).contains("rabbitmq caido");
        assertThat(message).contains("\"groupId\":\"g1\"");
        assertThat(message).contains("attempts=3");
    }

    private ILoggingEvent onlyLogEvent() {
        assertThat(logAppender.list).hasSize(1);
        return logAppender.list.get(0);
    }

    private static RankingChangedEvent ranking(String groupId) {
        return new RankingChangedEvent(groupId, List.of(), List.of(), "2026-01-01T00:00:00Z");
    }

    private static ChallengeEndedEvent challenge(String groupId, String challengeId) {
        return new ChallengeEndedEvent(groupId, challengeId, "2026-01-01T00:00:00Z");
    }

    private static StreakBrokenEvent streak(String userId, String groupId) {
        return new StreakBrokenEvent(userId, groupId, "2026-01-01T00:00:00Z");
    }
}
