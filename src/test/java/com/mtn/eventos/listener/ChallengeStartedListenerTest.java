package com.mtn.eventos.listener;

import com.google.cloud.firestore.DocumentChange;
import com.mtn.eventos.event.ChallengeStartedEvent;
import com.mtn.eventos.publisher.EventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static com.mtn.eventos.listener.ListenerTestDocs.challenge;
import static com.mtn.eventos.listener.ListenerTestDocs.snapshotOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ChallengeStartedListenerTest {

    private EventPublisher eventPublisher;
    private ChallengeStartedListener listener;

    @BeforeEach
    void setUp() {
        eventPublisher = mock(EventPublisher.class);
        listener = new ChallengeStartedListener(eventPublisher);
    }

    @Test
    void initialSnapshotWithActiveChallengeDoesNotPublish() {
        listener.onEvent(snapshotOf(challenge(DocumentChange.Type.ADDED, "g1", "c1", "active")), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void challengeCreatedActiveAfterInitialSnapshotPublishes() {
        listener.onEvent(snapshotOf(), null);

        listener.onEvent(snapshotOf(challenge(DocumentChange.Type.ADDED, "g1", "c1", "active")), null);

        ArgumentCaptor<ChallengeStartedEvent> captor = ArgumentCaptor.forClass(ChallengeStartedEvent.class);
        verify(eventPublisher).publishChallengeStarted(captor.capture());
        assertThat(captor.getValue().getGroupId()).isEqualTo("g1");
        assertThat(captor.getValue().getChallengeId()).isEqualTo("c1");
    }

    @Test
    void challengeCreatedNotActiveDoesNotPublish() {
        listener.onEvent(snapshotOf(), null);

        listener.onEvent(snapshotOf(challenge(DocumentChange.Type.ADDED, "g1", "c1", "pending")), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void transitionToActivePublishes() {
        listener.onEvent(snapshotOf(challenge(DocumentChange.Type.ADDED, "g1", "c1", "pending")), null);

        listener.onEvent(snapshotOf(challenge(DocumentChange.Type.MODIFIED, "g1", "c1", "active")), null);

        verify(eventPublisher).publishChallengeStarted(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void modifiedWhileAlreadyActiveDoesNotPublish() {
        listener.onEvent(snapshotOf(challenge(DocumentChange.Type.ADDED, "g1", "c1", "active")), null);

        listener.onEvent(snapshotOf(challenge(DocumentChange.Type.MODIFIED, "g1", "c1", "active")), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void transitionToClosedDoesNotPublish() {
        listener.onEvent(snapshotOf(challenge(DocumentChange.Type.ADDED, "g1", "c1", "active")), null);

        listener.onEvent(snapshotOf(challenge(DocumentChange.Type.MODIFIED, "g1", "c1", "closed")), null);

        verifyNoInteractions(eventPublisher);
    }
}
