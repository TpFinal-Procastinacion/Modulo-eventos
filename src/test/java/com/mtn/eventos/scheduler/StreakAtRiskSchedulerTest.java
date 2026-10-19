package com.mtn.eventos.scheduler;

import com.google.cloud.Timestamp;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.mtn.eventos.event.StreakAtRiskEvent;
import com.mtn.eventos.publisher.EventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StreakAtRiskSchedulerTest {

    private static final ZoneId ZONE = ZoneId.of("America/Argentina/Buenos_Aires");
    private static final ZonedDateTime EVENING = ZonedDateTime.of(2026, 10, 6, 21, 0, 0, 0, ZONE);

    private Firestore firestore;
    private EventPublisher eventPublisher;
    private StreakAtRiskScheduler scheduler;

    @BeforeEach
    void setUp() {
        firestore = mock(Firestore.class);
        eventPublisher = mock(EventPublisher.class);
        scheduler = new StreakAtRiskScheduler(firestore, eventPublisher,
                Clock.fixed(EVENING.toInstant(), ZONE), ZONE, 20);
    }

    @Test
    void userWithStreakAndNoUsageTodayIsAtRisk() {
        scheduler.processUsers(List.of(user("u1", 5L, EVENING.minusDays(1))), EVENING);

        ArgumentCaptor<StreakAtRiskEvent> captor = ArgumentCaptor.forClass(StreakAtRiskEvent.class);
        verify(eventPublisher).publishStreakAtRisk(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo("u1");
        assertThat(captor.getValue().getStreakDays()).isEqualTo(5);
    }

    @Test
    void userWithUsageTodayIsNotAtRisk() {
        scheduler.processUsers(List.of(user("u1", 5L, EVENING.minusHours(2))), EVENING);

        verify(eventPublisher, never()).publishStreakAtRisk(any());
    }

    @Test
    void userWithoutStreakIsNotAtRisk() {
        scheduler.processUsers(List.of(user("u1", 0L, null)), EVENING);

        verify(eventPublisher, never()).publishStreakAtRisk(any());
    }

    @Test
    void userWithoutLastUsageAtFallsBackToLastSyncToday() {
        DocumentSnapshot u1 = user("u1", 5L, null);
        when(u1.getTimestamp("lastSync")).thenReturn(
                Timestamp.ofTimeSecondsAndNanos(EVENING.minusHours(1).toEpochSecond(), 0));

        scheduler.processUsers(List.of(u1), EVENING);

        verify(eventPublisher, never()).publishStreakAtRisk(any());
    }

    @Test
    void userWithoutLastUsageAtAndOldLastSyncIsAtRisk() {
        DocumentSnapshot u1 = user("u1", 5L, null);
        when(u1.getTimestamp("lastSync")).thenReturn(
                Timestamp.ofTimeSecondsAndNanos(EVENING.minusDays(2).toEpochSecond(), 0));

        scheduler.processUsers(List.of(u1), EVENING);

        verify(eventPublisher).publishStreakAtRisk(any());
    }

    @Test
    void lastUsageAtTakesPrecedenceOverLastSync() {
        DocumentSnapshot u1 = user("u1", 5L, EVENING.minusDays(1));
        when(u1.getTimestamp("lastSync")).thenReturn(
                Timestamp.ofTimeSecondsAndNanos(EVENING.minusHours(1).toEpochSecond(), 0));

        scheduler.processUsers(List.of(u1), EVENING);

        verify(eventPublisher).publishStreakAtRisk(any());
    }

    @Test
    void sameUserIsNotifiedOnlyOncePerDay() {
        DocumentSnapshot u1 = user("u1", 5L, null);

        scheduler.processUsers(List.of(u1), EVENING);
        scheduler.processUsers(List.of(u1), EVENING.plusMinutes(15));
        scheduler.processUsers(List.of(u1), EVENING.plusDays(1));

        verify(eventPublisher, times(2)).publishStreakAtRisk(any());
    }

    @Test
    void checkBeforeAlertHourDoesNotQueryFirestore() {
        StreakAtRiskScheduler morning = new StreakAtRiskScheduler(firestore, eventPublisher,
                Clock.fixed(EVENING.withHour(10).toInstant(), ZONE), ZONE, 20);

        morning.check();

        verifyNoInteractions(firestore, eventPublisher);
    }

    private static DocumentSnapshot user(String userId, Long streakDays, ZonedDateTime lastUsageAt) {
        DocumentSnapshot document = mock(DocumentSnapshot.class);
        when(document.getId()).thenReturn(userId);
        when(document.getLong("streakDays")).thenReturn(streakDays);
        when(document.getTimestamp("lastUsageAt")).thenReturn(lastUsageAt == null ? null
                : Timestamp.ofTimeSecondsAndNanos(lastUsageAt.toEpochSecond(), 0));
        return document;
    }
}
