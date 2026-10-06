package com.mtn.eventos.listener;

import com.google.cloud.firestore.DocumentChange;
import com.mtn.eventos.event.StreakMilestoneEvent;
import com.mtn.eventos.publisher.EventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static com.mtn.eventos.listener.ListenerTestDocs.snapshotOf;
import static com.mtn.eventos.listener.ListenerTestDocs.user;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class StreakMilestoneListenerTest {

    private EventPublisher eventPublisher;
    private StreakMilestoneListener listener;

    @BeforeEach
    void setUp() {
        eventPublisher = mock(EventPublisher.class);
        listener = new StreakMilestoneListener(eventPublisher);
    }

    @Test
    void reachingSevenDaysPublishesMilestone() {
        listener.onEvent(snapshotOf(user(DocumentChange.Type.ADDED, "u1", 6L)), null);

        listener.onEvent(snapshotOf(user(DocumentChange.Type.MODIFIED, "u1", 7L)), null);

        ArgumentCaptor<StreakMilestoneEvent> captor = ArgumentCaptor.forClass(StreakMilestoneEvent.class);
        verify(eventPublisher).publishStreakMilestone(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo("u1");
        assertThat(captor.getValue().getStreakDays()).isEqualTo(7);
    }

    @Test
    void increaseThatDoesNotCrossAMilestoneDoesNotPublish() {
        listener.onEvent(snapshotOf(user(DocumentChange.Type.ADDED, "u1", 7L)), null);

        listener.onEvent(snapshotOf(user(DocumentChange.Type.MODIFIED, "u1", 8L)), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void seedingAUserAlreadyPastAMilestoneDoesNotPublish() {
        listener.onEvent(snapshotOf(user(DocumentChange.Type.ADDED, "u1", 30L)), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void modifiedWithoutKnownPreviousValueDoesNotPublish() {
        listener.onEvent(snapshotOf(user(DocumentChange.Type.MODIFIED, "u1", 7L)), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void highestMilestoneCrossedPicksTheLargest() {
        assertThat(StreakMilestoneListener.highestMilestoneCrossed(5, 31)).isEqualTo(30);
        assertThat(StreakMilestoneListener.highestMilestoneCrossed(29, 30)).isEqualTo(30);
        assertThat(StreakMilestoneListener.highestMilestoneCrossed(30, 31)).isNull();
        assertThat(StreakMilestoneListener.highestMilestoneCrossed(10, 2)).isNull();
    }
}
