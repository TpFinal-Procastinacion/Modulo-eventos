package com.mtn.eventos.listener;

import com.google.cloud.firestore.DocumentChange;
import com.mtn.eventos.event.MemberJoinedEvent;
import com.mtn.eventos.publisher.EventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static com.mtn.eventos.listener.ListenerTestDocs.member;
import static com.mtn.eventos.listener.ListenerTestDocs.snapshotOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class MemberJoinedListenerTest {

    private EventPublisher eventPublisher;
    private MemberJoinedListener listener;

    @BeforeEach
    void setUp() {
        eventPublisher = mock(EventPublisher.class);
        listener = new MemberJoinedListener(eventPublisher);
    }

    @Test
    void initialSnapshotDoesNotPublish() {
        listener.onEvent(snapshotOf(member(DocumentChange.Type.ADDED, "g1", "u1")), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void memberAddedAfterInitialSnapshotPublishes() {
        listener.onEvent(snapshotOf(), null);

        listener.onEvent(snapshotOf(member(DocumentChange.Type.ADDED, "g1", "u2")), null);

        ArgumentCaptor<MemberJoinedEvent> captor = ArgumentCaptor.forClass(MemberJoinedEvent.class);
        verify(eventPublisher).publishMemberJoined(captor.capture());
        assertThat(captor.getValue().getGroupId()).isEqualTo("g1");
        assertThat(captor.getValue().getUserId()).isEqualTo("u2");
    }

    @Test
    void modifiedAndRemovedMembersDoNotPublish() {
        listener.onEvent(snapshotOf(), null);

        listener.onEvent(snapshotOf(
                member(DocumentChange.Type.MODIFIED, "g1", "u1"),
                member(DocumentChange.Type.REMOVED, "g1", "u2")), null);

        verifyNoInteractions(eventPublisher);
    }
}
